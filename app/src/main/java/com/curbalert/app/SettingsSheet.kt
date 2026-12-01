package com.curbalert.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.curbalert.app.auto.DriveDetection
import com.curbalert.app.data.Prefs

private fun granted(ctx: Context, p: String) =
    ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

private fun hasBackgroundLocation(ctx: Context) =
    Build.VERSION.SDK_INT < 29 || granted(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION)

@SuppressLint("MissingPermission")
private fun pairedDevices(ctx: Context): List<Pair<String, String>> {
    if (Build.VERSION.SDK_INT >= 31 && !granted(ctx, Manifest.permission.BLUETOOTH_CONNECT)) return emptyList()
    val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
    return runCatching { adapter.bondedDevices.map { (it.name ?: it.address) to it.address } }
        .getOrDefault(emptyList()).sortedBy { it.first.lowercase() }
}

/** Checklist of everything auto-detect needs, a test button, and the recent activity log. */
@Composable
private fun AutoDetectStatus(prefs: Prefs, btName: String?, drive: Boolean) {
    val ctx = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(2000); tick++ } }
    @Suppress("UNUSED_EXPRESSION") tick // re-read statuses every 2 s (e.g. after returning from Android settings)

    val btPerm = Build.VERSION.SDK_INT < 31 || granted(ctx, Manifest.permission.BLUETOOTH_CONNECT)
    val fine = granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
    val bg = hasBackgroundLocation(ctx)
    val notif = androidx.core.app.NotificationManagerCompat.from(ctx).areNotificationsEnabled()
    val battery = ctx.getSystemService(android.os.PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) == true

    Text("Auto-detect checklist", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
    @Composable fun row(ok: Boolean, text: String, fix: String? = null, onFix: (() -> Unit)? = null) {
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (ok) "✅" else "❌", Modifier.width(28.dp))
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            if (!ok && onFix != null) TextButton(onClick = onFix) { Text(fix ?: "Fix") }
        }
    }
    val openAppSettings = {
        ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
    }
    row(btName != null || drive, if (btName != null) "Car chosen: $btName" else if (drive) "Driving detection on" else "Car Bluetooth chosen (above)")
    if (btName != null) row(btPerm, "Nearby devices (Bluetooth) permission", "Open", openAppSettings)
    row(fine, "Precise location", "Open", openAppSettings)
    row(bg, "Location: Allow all the time", "Open", openAppSettings)
    row(notif, "Notifications allowed", "Open", openAppSettings)
    row(battery, "Battery: Unrestricted", "Open") {
        ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }

    Spacer(Modifier.height(8.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            com.curbalert.app.auto.AutoLog.add(ctx, "Test started from Settings")
            com.curbalert.app.auto.AutoParkWorker.enqueue(ctx, "test")
        }) { Text("Test: save spot now") }
        TextButton(onClick = { com.curbalert.app.auto.AutoLog.clear(ctx); tick++ }) { Text("Clear log") }
    }
    Text("The test runs the same steps as a real disconnect: background GPS fix → save spot → notification.",
        style = MaterialTheme.typography.bodySmall, color = Color.Gray)

    Spacer(Modifier.height(8.dp))
    Text("Recent activity", fontWeight = FontWeight.SemiBold)
    val log = remember(tick) { com.curbalert.app.auto.AutoLog.read(ctx) }
    if (log.isEmpty()) Text("Nothing yet. Connect to your car's Bluetooth — you should see a \"connected\" line here.",
        style = MaterialTheme.typography.bodySmall, color = Color.Gray)
    log.take(25).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(prefs: Prefs, radius: Int, onRadius: (Int) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var temp by remember { mutableFloatStateOf(radius.toFloat()) }
    var btName by remember { mutableStateOf(prefs.carBtName) }
    var drive by remember { mutableStateOf(prefs.driveDetect) }
    var bgOk by remember { mutableStateOf(hasBackgroundLocation(ctx)) }
    var showDevices by remember { mutableStateOf(false) }
    var explainBg by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<String?>(null) }

    val bgLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        bgOk = ok || hasBackgroundLocation(ctx)
        if (!bgOk) note = "Location is not set to \"Allow all the time\", so auto-detect can't save your spot while the app is closed."
    }
    fun ensureBackground() { if (!hasBackgroundLocation(ctx)) explainBg = true }

    val btLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) showDevices = true else note = "Bluetooth permission is needed to see your car."
    }
    val arLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok && DriveDetection.start(ctx)) {
            drive = true; prefs.driveDetect = true; ensureBackground()
        } else note = "Physical activity permission is needed for driving detection."
    }

    ModalBottomSheet(onDismissRequest = { onRadius(temp.toInt()); onDismiss() }) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(bottom = 32.dp)) {
            Text("Settings", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(12.dp))

            Text("Alert radius", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("Alert me about closures, film shoots and events within ${temp.toInt()} ft of my car.")
            Slider(value = temp, onValueChange = { temp = it }, valueRange = 100f..2000f, steps = 18,
                onValueChangeFinished = { onRadius(temp.toInt()) })

            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            Text("Auto-detect parking", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text("Save your spot automatically when you park, without opening the app.",
                style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            Spacer(Modifier.height(10.dp))

            // Bluetooth
            Text("🔵 Car Bluetooth", fontWeight = FontWeight.SemiBold)
            Text(
                if (btName != null) "When your phone disconnects from \"$btName\" and doesn't reconnect within 1 minute, your spot is saved."
                else "Pick your car's Bluetooth. When the phone disconnects (engine off), your spot is saved.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (Build.VERSION.SDK_INT >= 31 && !granted(ctx, Manifest.permission.BLUETOOTH_CONNECT))
                        btLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
                    else showDevices = true
                }) { Text(if (btName == null) "Choose car" else "Change") }
                if (btName != null) OutlinedButton(onClick = {
                    prefs.carBtAddress = null; prefs.carBtName = null; btName = null
                }) { Text("Turn off") }
            }

            Spacer(Modifier.height(14.dp))
            // Driving detection
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("🚗 Driving detection", fontWeight = FontWeight.SemiBold)
                    Text("For cars without Bluetooth: saves your spot when Android notices you stopped driving and you don't start again within 3 minutes. Ignored while a car Bluetooth is chosen.",
                        style = MaterialTheme.typography.bodyMedium)
                }
                Switch(checked = drive, onCheckedChange = { on ->
                    if (on) {
                        if (Build.VERSION.SDK_INT >= 29 && !granted(ctx, Manifest.permission.ACTIVITY_RECOGNITION))
                            arLauncher.launch(Manifest.permission.ACTIVITY_RECOGNITION)
                        else if (DriveDetection.start(ctx)) { drive = true; prefs.driveDetect = true; ensureBackground() }
                    } else {
                        DriveDetection.stop(ctx); drive = false; prefs.driveDetect = false
                    }
                })
            }

            if ((btName != null || drive) && !bgOk) {
                Spacer(Modifier.height(12.dp))
                Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3E0))) {
                    Column(Modifier.padding(12.dp)) {
                        Text("⚠ Location must be \"Allow all the time\"", fontWeight = FontWeight.SemiBold)
                        Text("Auto-detect runs while the app is closed, so it needs background location.",
                            style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { explainBg = true }) { Text("Fix it") }
                    }
                }
            }
            note?.let { Spacer(Modifier.height(8.dp)); Text(it, color = Color(0xFFB3261E), style = MaterialTheme.typography.bodySmall) }

            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            AutoDetectStatus(prefs, btName, drive)

            HorizontalDivider(Modifier.padding(vertical = 12.dp))
            Text("Borough: Queens (other boroughs coming)", style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            TextButton(onClick = {
                ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
            }) { Text("Open Android app settings (battery, permissions)") }
        }
    }

    if (showDevices) {
        val devices = remember { pairedDevices(ctx) }
        AlertDialog(
            onDismissRequest = { showDevices = false },
            title = { Text("Which one is your car?") },
            text = {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    if (devices.isEmpty()) Text("No paired Bluetooth devices found. Pair your phone with the car first.")
                    devices.forEach { (name, addr) ->
                        Text(name, Modifier.fillMaxWidth().clickable {
                            prefs.carBtAddress = addr; prefs.carBtName = name; btName = name
                            showDevices = false; ensureBackground()
                        }.padding(vertical = 12.dp))
                        HorizontalDivider()
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showDevices = false }) { Text("Cancel") } },
        )
    }

    if (explainBg) {
        AlertDialog(
            onDismissRequest = { explainBg = false },
            title = { Text("Allow location all the time") },
            text = { Text("On the next screen, choose \"Allow all the time\". CurbAlert only reads your location at the moment you park, to save the spot.") },
            confirmButton = {
                TextButton(onClick = {
                    explainBg = false
                    if (Build.VERSION.SDK_INT >= 29) bgLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                }) { Text("Continue") }
            },
            dismissButton = { TextButton(onClick = { explainBg = false }) { Text("Not now") } },
        )
    }
}
