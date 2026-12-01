package com.curbalert.app.auto

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.curbalert.app.Notifier
import com.curbalert.app.data.CarSpot
import com.curbalert.app.data.NycRepository
import com.curbalert.app.data.Prefs
import com.curbalert.app.work.CheckWorker
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.time.format.DateTimeFormatter
import kotlin.coroutines.resume

/**
 * Bluetooth connection changes. Listens to three signals because cars differ:
 *  - ACL_CONNECTED / ACL_DISCONNECTED (low-level link)
 *  - Headset (hands-free calling) profile state — older cars like a 2012 Accord mainly use this
 *  - A2DP (music) profile state
 * Any "disconnected" from the chosen car triggers the auto-park.
 */
class BluetoothReceiver : BroadcastReceiver() {
    @SuppressLint("MissingPermission")
    override fun onReceive(ctx: Context, intent: Intent) {
        val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        val addr = device?.address ?: return
        val name = runCatching { device.name }.getOrNull() ?: addr
        val prefs = Prefs(ctx)
        val isCar = addr.equals(prefs.carBtAddress, ignoreCase = true)

        val event = when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> "connected"
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> "disconnected"
            BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED, BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                val profile = if (intent.action == BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED) "hands-free" else "audio"
                when (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)) {
                    BluetoothProfile.STATE_CONNECTED -> "$profile connected"
                    BluetoothProfile.STATE_DISCONNECTED -> "$profile disconnected"
                    else -> return
                }
            }
            else -> return
        }
        AutoLog.add(ctx, "Bluetooth $event: $name${if (isCar) " (your car)" else ""}")
        if (!isCar) return
        if (event.endsWith("disconnected")) {
            AutoParkWorker.enqueue(ctx, "Bluetooth")
        } else {
            prefs.lastCarConnectMillis = System.currentTimeMillis()
            if (prefs.candidate != null) {
                AutoLog.add(ctx, "Car reconnected — cancelled pending spot (not parked)")
                prefs.clearCandidate()
                ConfirmParkWorker.cancel(ctx)
            }
        }
    }
}

/** Driving ended (left IN_VEHICLE). */
class DriveTransitionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val prefs = Prefs(ctx)
        if (!prefs.driveDetect || !ActivityTransitionResult.hasResult(intent)) return
        val result = ActivityTransitionResult.extractResult(intent) ?: return
        for (e in result.transitionEvents) {
            if (e.activityType != DetectedActivity.IN_VEHICLE) continue
            if (e.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER) {
                AutoLog.add(ctx, "Driving started")
                prefs.lastDriveStartMillis = System.currentTimeMillis()
                if (prefs.candidate?.source == "driving detection") {
                    AutoLog.add(ctx, "Still driving — cancelled pending spot (was a stop, not parking)")
                    prefs.clearCandidate()
                    ConfirmParkWorker.cancel(ctx)
                }
            } else {
                if (prefs.carBtAddress != null) {
                    AutoLog.add(ctx, "Driving stopped — ignored (car Bluetooth is set; using that instead)")
                } else {
                    AutoLog.add(ctx, "Driving stopped")
                    AutoParkWorker.enqueue(ctx, "driving detection")
                }
            }
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && Prefs(ctx).driveDetect) DriveDetection.start(ctx)
    }
}

object DriveDetection {
    private fun pending(ctx: Context): PendingIntent = PendingIntent.getBroadcast(
        ctx, 77, Intent(ctx, DriveTransitionReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
    )

    @SuppressLint("MissingPermission")
    fun start(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 29 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED
        ) return false
        val req = ActivityTransitionRequest(
            listOf(
                ActivityTransition.Builder().setActivityType(DetectedActivity.IN_VEHICLE)
                    .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build(),
                ActivityTransition.Builder().setActivityType(DetectedActivity.IN_VEHICLE)
                    .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_EXIT).build(),
            ),
        )
        ActivityRecognition.getClient(ctx).requestActivityTransitionUpdates(req, pending(ctx))
        return true
    }

    @SuppressLint("MissingPermission")
    fun stop(ctx: Context) {
        runCatching { ActivityRecognition.getClient(ctx).removeActivityTransitionUpdates(pending(ctx)) }
    }
}

/**
 * Gets a fresh GPS fix, saves it as the car's spot, tells the user what the block's rules are,
 * and kicks off the regular alert check.
 */
class AutoParkWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val source = inputData.getString("source") ?: "auto"
        AutoLog.add(ctx, "Saving spot ($source)…")
        val fine = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val bg = Build.VERSION.SDK_INT < 29 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine || !bg) AutoLog.add(ctx, "⚠ Location permission: precise=${fine}, all-the-time=${bg}")
        val loc = freshLocation(ctx)
        if (loc == null) {
            AutoLog.add(ctx, "✗ No location fix — spot not saved")
            Notifier.show(ctx, Notifier.CH_PARKED, 2001, "Couldn't save your parking spot",
                "No location fix after $source. Open CurbAlert and tap Park here.")
            return Result.success()
        }
        val prefs = Prefs(ctx)
        val now = System.currentTimeMillis()
        prefs.setCandidate(loc.latitude, loc.longitude, loc.accuracy, now, source)
        if (source == "test") return commitCandidate(ctx)
        val waitSec = if (source == "Bluetooth") 60L else 180L
        AutoLog.add(ctx, "Possible parking spot captured (±${loc.accuracy.toInt()} m) — confirming in ${if (waitSec < 120) "$waitSec s" else "${waitSec / 60} min"}")
        ConfirmParkWorker.schedule(ctx, waitSec)
        return Result.success()
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val n = NotificationCompat.Builder(applicationContext, Notifier.CH_PARKED)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("Saving parking spot…")
            .build()
        return ForegroundInfo(2002, n)
    }

    @SuppressLint("MissingPermission")
    private suspend fun freshLocation(ctx: Context): Location? = AutoLocation.fresh(ctx)

    companion object {
        fun enqueue(ctx: Context, source: String) {
            val req = OneTimeWorkRequestBuilder<AutoParkWorker>()
                .setInputData(workDataOf("source" to source))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("auto-park", ExistingWorkPolicy.KEEP, req)
        }
    }
}

/** Runs after the waiting period: if the car didn't reconnect / driving didn't resume, the spot becomes the car's. */
class ConfirmParkWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val prefs = Prefs(ctx)
        val c = prefs.candidate ?: return Result.success()
        val reconnected = c.source == "Bluetooth" && prefs.lastCarConnectMillis > c.time
        val resumed = c.source == "driving detection" && prefs.lastDriveStartMillis > c.time
        if (reconnected || resumed) {
            AutoLog.add(ctx, "Pending spot discarded (${if (reconnected) "car reconnected" else "driving resumed"})")
            prefs.clearCandidate()
            return Result.success()
        }
        return commitCandidate(ctx)
    }

    companion object {
        fun schedule(ctx: Context, delaySec: Long) {
            val req = OneTimeWorkRequestBuilder<ConfirmParkWorker>()
                .setInitialDelay(delaySec, java.util.concurrent.TimeUnit.SECONDS).build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("confirm-park", ExistingWorkPolicy.REPLACE, req)
        }
        fun cancel(ctx: Context) = WorkManager.getInstance(ctx).cancelUniqueWork("confirm-park")
    }
}

/** Makes the pending candidate the car's spot, tells the user the block's rules, starts alert checks. */
private suspend fun commitCandidate(ctx: Context): androidx.work.ListenableWorker.Result {
    val prefs = Prefs(ctx)
    val c = prefs.candidate ?: return androidx.work.ListenableWorker.Result.success()
    prefs.clearCandidate()
    prefs.car = CarSpot(c.lat, c.lon, c.time)
    AutoLog.add(ctx, "✓ Spot saved (±${c.acc.toInt()} m)")
    val source = c.source
    val loc = object { val latitude = c.lat; val longitude = c.lon; val accuracy = c.acc }
    run {
        val block = runCatching { NycRepository.blockInfo(loc.latitude, loc.longitude, includeRestrictions = false) }.getOrNull()
        val tf = DateTimeFormatter.ofPattern("h:mm a")
        val text = buildString {
            if (block == null) append("Spot saved. Couldn't load the street rules yet — tap to check.")
            else {
                append("${block.street} (${block.fromStreet} – ${block.toStreet}). ")
                if (block.sides.isEmpty()) append("No street cleaning on this block.")
                else append(block.sides.joinToString("; ") { s ->
                    val side = NycRepository.sideName(s.side)?.replaceFirstChar { it.uppercase() } ?: s.side
                    side + " side: " + s.rules.joinToString(", ") { r ->
                        val days = r.days.sortedBy { it.value }.joinToString("/") { it.name.take(3).lowercase().replaceFirstChar { c -> c.uppercase() } }
                        if (r.start != null && r.end != null) "$days ${r.start.format(tf)}–${r.end.format(tf)}" else days
                    }
                })
            }
            if (loc.accuracy > 40) append("\nGPS was rough (±${loc.accuracy.toInt()} m) — check the pin.")
        }
        Notifier.show(ctx, Notifier.CH_PARKED, 2001, "🚗 Parked ($source)", text)
        CheckWorker.runNow(ctx)
    }
    return androidx.work.ListenableWorker.Result.success()
}

object AutoLocation {
    /** High-accuracy fix (up to 30 s), falling back to the cached position. */
    @SuppressLint("MissingPermission")
    suspend fun fresh(ctx: Context): Location? {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return null
        val fused = LocationServices.getFusedLocationProviderClient(ctx)
        val cts = CancellationTokenSource()
        val fresh = withTimeoutOrNull(30_000) {
            suspendCancellableCoroutine<Location?> { cont ->
                fused.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, cts.token)
                    .addOnSuccessListener { cont.resume(it) }
                    .addOnFailureListener { cont.resume(null) }
                cont.invokeOnCancellation { cts.cancel() }
            }
        }
        if (fresh != null) return fresh
        return suspendCancellableCoroutine { cont ->
            fused.lastLocation.addOnSuccessListener { cont.resume(it) }.addOnFailureListener { cont.resume(null) }
        }
    }
}
