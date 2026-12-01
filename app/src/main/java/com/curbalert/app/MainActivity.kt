package com.curbalert.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.curbalert.app.data.*
import com.curbalert.app.work.CheckWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.coroutines.resume

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MaterialTheme { AppScreen() } }
    }
}

private val QUEENS_CENTER = GeoPoint(40.7282, -73.7949)
private val TF = DateTimeFormatter.ofPattern("h:mm a")
private val DF = DateTimeFormatter.ofPattern("EEE MMM d")
private val DTF = DateTimeFormatter.ofPattern("EEE MMM d, h:mm a")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScreen() {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val scope = rememberCoroutineScope()

    var car by remember { mutableStateOf(prefs.car) }
    var radius by remember { mutableIntStateOf(prefs.radiusFeet) }
    var report by remember { mutableStateOf<SpotReport?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showSheet by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }

    fun refresh() {
        val c = car ?: return
        loading = true; error = null
        scope.launch {
            try {
                report = withContext(Dispatchers.IO) { NycRepository.report(c, radius) }
                error = report?.errors?.firstOrNull()
            } catch (e: Exception) {
                error = e.message ?: "Couldn't reach NYC data"
            }
            loading = false
        }
    }

    fun park(lat: Double, lon: Double) {
        val spot = CarSpot(lat, lon, System.currentTimeMillis())
        prefs.car = spot
        car = spot
        report = null
        refresh()
        CheckWorker.runNow(ctx)
        showSheet = true
    }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { }
    LaunchedEffect(Unit) {
        val wanted = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        val missing = wanted.filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) permLauncher.launch(missing.toTypedArray())
        refresh()
    }

    Box(Modifier.fillMaxSize()) {
        CarMap(car = car, radiusFeet = radius, onLongPress = { lat, lon -> park(lat, lon) }, onCarTap = { showSheet = true })

        Card(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(12.dp).navigationBarsPadding(),
            elevation = CardDefaults.cardElevation(6.dp),
        ) {
            Column(Modifier.padding(14.dp)) {
                Text(
                    if (car == null) "Long-press the map where you parked, or use GPS."
                    else summaryLine(report, loading),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (error != null) Text("⚠ $error", color = Color(0xFFB3261E), style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = {
                        scope.launch {
                            val loc = currentLocation(ctx)
                            if (loc == null) error = "No GPS fix. Allow location, or long-press the map."
                            else park(loc.latitude, loc.longitude)
                        }
                    }) { Text("Park here (GPS)") }
                    if (car != null) OutlinedButton(onClick = { showSheet = true }) { Text("Details") }
                    TextButton(onClick = { showSettings = true }) { Text("Radius") }
                }
            }
        }
    }

    if (showSheet && car != null) {
        ModalBottomSheet(onDismissRequest = { showSheet = false }) {
            SpotDetails(report, loading, radius, onRefresh = { refresh() })
        }
    }

    if (showSettings) {
        var temp by remember { mutableFloatStateOf(radius.toFloat()) }
        AlertDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("Alert radius") },
            text = {
                Column {
                    Text("Alert me about closures, film shoots and events within ${temp.toInt()} ft of my car.")
                    Slider(value = temp, onValueChange = { temp = it }, valueRange = 100f..2000f, steps = 18)
                    Text("Borough: Queens (more boroughs coming)", style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    radius = temp.toInt(); prefs.radiusFeet = radius
                    showSettings = false; refresh(); CheckWorker.runNow(ctx)
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { showSettings = false }) { Text("Cancel") } },
        )
    }
}

private fun summaryLine(r: SpotReport?, loading: Boolean): String {
    if (loading && r == null) return "Checking your block…"
    if (r == null) return "Tap Details to check your block."
    val next = r.cleaning.mapNotNull { rule -> nextCleaning(rule)?.let { it to rule } }.minByOrNull { it.first }
    val cleaning = next?.let { (d, rule) ->
        "Next street cleaning: ${d.format(DF)}${rule.start?.let { " at ${it.format(TF)}" } ?: ""}"
    } ?: "No street cleaning signs found right next to your car."
    val n = r.restrictions.size
    return cleaning + if (n > 0) "\n⚠ $n closure/permit${if (n > 1) "s" else ""} nearby" else "\nNo closures or permits nearby."
}

/** Next date (today included if the window hasn't started) this rule applies, skipping ASP holidays. */
fun nextCleaning(rule: CleaningRule): LocalDate? {
    if (rule.days.isEmpty()) return null
    val today = LocalDate.now()
    for (i in 0..14) {
        val d = today.plusDays(i.toLong())
        if (d.dayOfWeek !in rule.days || AspCalendar.isSuspended(d)) continue
        if (i == 0 && rule.start != null && LocalTime.now() >= rule.start) continue
        return d
    }
    return null
}

@Composable
private fun SpotDetails(r: SpotReport?, loading: Boolean, radius: Int, onRefresh: () -> Unit) {
    LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(r?.carStreet ?: "Your car", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (loading) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else TextButton(onClick = onRefresh) { Text("Refresh") }
            }
            Spacer(Modifier.height(8.dp))
            Text("Street cleaning", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        val cleaning = r?.cleaning.orEmpty()
        if (cleaning.isEmpty()) item { Text(if (r == null) "Loading…" else "No broom signs found within ~150 ft. Check the posted signs.") }
        items(cleaning) { c ->
            Column(Modifier.padding(vertical = 6.dp)) {
                val next = nextCleaning(c)
                Text(
                    buildString {
                        append(c.days.sortedBy { it.value }.joinToString(", ") { it.name.take(3).lowercase().replaceFirstChar { ch -> ch.uppercase() } })
                        if (c.start != null && c.end != null) append("  ${c.start.format(TF)}–${c.end.format(TF)}")
                    }.ifBlank { "Schedule unreadable" },
                    fontWeight = FontWeight.SemiBold,
                )
                Text("${c.street}${c.side?.let { " ($it side)" } ?: ""} · ${(c.distanceMeters * 3.28).toInt()} ft away", style = MaterialTheme.typography.bodySmall)
                if (next != null) Text("Next: ${next.format(DF)}", style = MaterialTheme.typography.bodySmall)
                Text(c.signText, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
        }
        item {
            Spacer(Modifier.height(16.dp))
            Text("Closures, film shoots & events (within $radius ft)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        val temp = r?.restrictions.orEmpty()
        if (temp.isEmpty()) item { Text(if (r == null) "Loading…" else "Nothing scheduled nearby right now.") }
        items(temp) { t ->
            Column(Modifier.padding(vertical = 6.dp)) {
                Text(t.kind.label + if (t.approximate) " · nearby block" else "", fontWeight = FontWeight.SemiBold)
                Text(t.location)
                Text(listOfNotNull(t.start?.format(DTF), t.end?.format(DTF)).joinToString(" → "), style = MaterialTheme.typography.bodySmall)
                if (t.title.isNotBlank()) Text(t.title, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            }
        }
        item {
            Spacer(Modifier.height(12.dp))
            Text(
                "Data: NYC Open Data. Always read the posted signs — city data can lag or miss temporary signs.",
                style = MaterialTheme.typography.bodySmall, color = Color.Gray,
            )
        }
    }
}

@Composable
private fun CarMap(car: CarSpot?, radiusFeet: Int, onLongPress: (Double, Double) -> Unit, onCarTap: () -> Unit) {
    val ctx = LocalContext.current
    val longPress by rememberUpdatedState(onLongPress)
    val carTap by rememberUpdatedState(onCarTap)
    val mapView = remember {
        MapView(ctx).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            controller.setZoom(if (car != null) 17.0 else 12.0)
            controller.setCenter(car?.let { GeoPoint(it.lat, it.lon) } ?: QUEENS_CENTER)
            overlays.add(MapEventsOverlay(object : MapEventsReceiver {
                override fun singleTapConfirmedHelper(p: GeoPoint?) = false
                override fun longPressHelper(p: GeoPoint?): Boolean {
                    p?.let { longPress(it.latitude, it.longitude) }
                    return true
                }
            }))
        }
    }
    DisposableEffect(Unit) {
        mapView.onResume()
        onDispose { mapView.onPause(); mapView.onDetach() }
    }
    AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize(), update = { mv ->
        mv.overlays.removeAll { it is Marker || it is Polygon }
        if (car != null) {
            val pt = GeoPoint(car.lat, car.lon)
            mv.overlays.add(Polygon(mv).apply {
                setPoints(Polygon.pointsAsCircle(pt, radiusFeet / 3.28))
                fillPaint.color = 0x221F6F5C
                outlinePaint.color = 0xAA1F6F5C.toInt()
                outlinePaint.strokeWidth = 3f
                setOnClickListener { _, _, _ -> false }
            })
            mv.overlays.add(Marker(mv).apply {
                position = pt
                icon = ContextCompat.getDrawable(ctx, R.drawable.ic_car_marker)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                title = "Your car"
                setOnMarkerClickListener { _, _ -> carTap(); true }
            })
            mv.controller.animateTo(pt)
        }
        mv.invalidate()
    })
}

@SuppressLint("MissingPermission")
private suspend fun currentLocation(ctx: Context): Location? {
    if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
    ) return null
    val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    val provider = when {
        lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
        lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
        else -> return null
    }
    if (Build.VERSION.SDK_INT >= 30) {
        val fresh = suspendCancellableCoroutine<Location?> { cont ->
            lm.getCurrentLocation(provider, null, ContextCompat.getMainExecutor(ctx)) { cont.resume(it) }
        }
        if (fresh != null) return fresh
    }
    return lm.getLastKnownLocation(provider)
}
