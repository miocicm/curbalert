package com.curbalert.app.auto

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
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

/** Phone disconnected from a Bluetooth device. If it's the car, save the parking spot. */
class BluetoothReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != BluetoothDevice.ACTION_ACL_DISCONNECTED) return
        val prefs = Prefs(ctx)
        val target = prefs.carBtAddress ?: return
        val device: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
        if (device?.address.equals(target, ignoreCase = true)) {
            AutoParkWorker.enqueue(ctx, "Bluetooth")
        }
    }
}

/** Driving ended (left IN_VEHICLE). */
class DriveTransitionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (!Prefs(ctx).driveDetect || !ActivityTransitionResult.hasResult(intent)) return
        val result = ActivityTransitionResult.extractResult(intent) ?: return
        val stoppedDriving = result.transitionEvents.any {
            it.activityType == DetectedActivity.IN_VEHICLE && it.transitionType == ActivityTransition.ACTIVITY_TRANSITION_EXIT
        }
        if (stoppedDriving) AutoParkWorker.enqueue(ctx, "driving detection")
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
        val loc = freshLocation(ctx)
        if (loc == null) {
            Notifier.show(ctx, Notifier.CH_PARKED, 2001, "Couldn't save your parking spot",
                "No location fix after $source. Open CurbAlert and tap Park here.")
            return Result.success()
        }
        val prefs = Prefs(ctx)
        prefs.car = CarSpot(loc.latitude, loc.longitude, System.currentTimeMillis())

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
    private suspend fun freshLocation(ctx: Context): Location? {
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

    companion object {
        fun enqueue(ctx: Context, source: String) {
            val req = OneTimeWorkRequestBuilder<AutoParkWorker>()
                .setInputData(workDataOf("source" to source))
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("auto-park", ExistingWorkPolicy.REPLACE, req)
        }
    }
}
