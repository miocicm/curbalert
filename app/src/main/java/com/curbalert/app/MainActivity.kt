package com.curbalert.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.curbalert.app.data.*
import com.curbalert.app.work.CheckWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.osmdroid.events.MapEventsReceiver
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.MapEventsOverlay
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Overlay
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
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
private val CAR_GREEN = Color(0xFF1F6F5C)
private val CLOSURE_RED = Color(0xFFD32F2F)

/** Colors for the two curbs of a block, used on the map AND in the diagram. */
private val SIDE_COLORS = listOf(Color(0xFFEF6C00), Color(0xFF7B1FA2))

private data class CameraRequest(val point: GeoPoint, val zoom: Double, val nonce: Long = System.nanoTime())

/** A spot the user tapped / searched / long-pressed, with what we found there. */
private data class Inspect(
    val point: GeoPoint,
    val label: String? = null,         // search result label
    val loading: Boolean = true,
    val block: BlockInfo? = null,
    val error: String? = null,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppScreen() {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val placeStore = remember { PlaceStore(ctx) }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current

    var car by remember { mutableStateOf(prefs.car) }
    var radius by remember { mutableIntStateOf(prefs.radiusFeet) }
    var places by remember { mutableStateOf(placeStore.load()) }
    var report by remember { mutableStateOf<SpotReport?>(null) }
    var reportLoading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    var inspect by remember { mutableStateOf<Inspect?>(null) }
    var inspectJob by remember { mutableStateOf<Job?>(null) }
    var camera by remember { mutableStateOf<CameraRequest?>(null) }
    var focusedPlaceId by remember { mutableStateOf<String?>(null) }
    var myLocation by remember { mutableStateOf<GeoPoint?>(null) }
    var clock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(60_000); clock = System.currentTimeMillis() } }
    var locating by remember { mutableStateOf(false) }

    var query by remember { mutableStateOf("") }
    var suggestions by remember { mutableStateOf<List<SearchResult>>(emptyList()) }
    var searchMsg by remember { mutableStateOf<String?>(null) }

    var longPress by remember { mutableStateOf<GeoPoint?>(null) }
    var editing by remember { mutableStateOf<Place?>(null) }
    var showPlaces by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }

    fun refresh() {
        val c = car ?: return
        reportLoading = true; error = null
        scope.launch {
            try {
                report = withContext(Dispatchers.IO) { NycRepository.report(c, radius) }
                error = report?.errors?.firstOrNull()
            } catch (e: Exception) {
                error = e.message ?: "Couldn't reach NYC data"
            }
            reportLoading = false
        }
    }

    fun inspectAt(p: GeoPoint, label: String? = null) {
        inspectJob?.cancel()
        inspect = Inspect(p, label)
        inspectJob = scope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { NycRepository.blockInfo(p.latitude, p.longitude) } }
            if (inspect?.point == p) {
                inspect = inspect?.copy(
                    loading = false,
                    block = result.getOrNull(),
                    error = result.exceptionOrNull()?.let { it.message ?: "Couldn't reach NYC data" },
                )
            }
        }
    }

    fun park(lat: Double, lon: Double) {
        val spot = CarSpot(lat, lon, System.currentTimeMillis())
        prefs.car = spot
        car = spot
        report = null
        inspect = null
        camera = CameraRequest(GeoPoint(lat, lon), 18.0)
        refresh()
        CheckWorker.runNow(ctx)
        showDetails = true
    }

    fun savePlaces(list: List<Place>) { places = list; placeStore.save(list) }

    fun goTo(p: GeoPoint, zoom: Double = 18.0) { camera = CameraRequest(p, zoom) }

    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }
    LaunchedEffect(Unit) {
        val wanted = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        val missing = wanted.filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) permLauncher.launch(missing.toTypedArray())
        refresh()
    }

    // Typeahead (NYC GeoSearch), debounced.
    LaunchedEffect(query) {
        searchMsg = null
        if (query.trim().length < 3) { suggestions = emptyList(); return@LaunchedEffect }
        delay(350)
        suggestions = runCatching { withContext(Dispatchers.IO) { Geocoder.autocomplete(query) } }.getOrDefault(emptyList())
    }

    fun pickResult(r: SearchResult) {
        keyboard?.hide()
        suggestions = emptyList()
        query = r.label
        val p = GeoPoint(r.lat, r.lon)
        goTo(p, 18.0)
        inspectAt(p, r.label)
    }

    Box(Modifier.fillMaxSize()) {
        CarMap(
            car = car, radiusFeet = radius, places = places, focusedPlaceId = focusedPlaceId,
            inspect = inspect, camera = camera, myLocation = myLocation,
            onTap = { lat, lon -> keyboard?.hide(); suggestions = emptyList(); inspectAt(GeoPoint(lat, lon)) },
            onLongPress = { lat, lon -> longPress = GeoPoint(lat, lon) },
            onCarTap = { showDetails = true },
            onPlaceTap = { pl -> focusedPlaceId = pl.id; goTo(GeoPoint(pl.lat, pl.lon), 18.5) },
        )

        // ---------- Search bar ----------
        Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().statusBarsPadding().padding(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
            Card(Modifier.weight(1f), elevation = CardDefaults.cardElevation(6.dp), shape = RoundedCornerShape(28.dp)) {
                TextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Search an address or place") },
                    leadingIcon = { Icon(Icons.Filled.Search, null) },
                    trailingIcon = {
                        if (query.isNotEmpty()) IconButton(onClick = { query = ""; suggestions = emptyList() }) {
                            Icon(Icons.Filled.Close, "Clear")
                        }
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        val q = query
                        scope.launch {
                            val res = runCatching { withContext(Dispatchers.IO) { Geocoder.search(q) } }
                            val list = res.getOrDefault(emptyList())
                            when {
                                list.size == 1 -> pickResult(list[0])
                                list.isEmpty() -> searchMsg = if (res.isFailure) "Search failed — check your connection." else "No results for \"$q\"."
                                else -> suggestions = list
                            }
                        }
                    }),
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = Color.White, unfocusedContainerColor = Color.White,
                        focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    ),
                )
            }
            Spacer(Modifier.width(8.dp))
            // Find my car
            SmallFloatingActionButton(
                onClick = {
                    val c = car
                    if (c == null) error = "No parking spot saved yet. Tap Park here, or long-press where you parked."
                    else { inspect = null; goTo(GeoPoint(c.lat, c.lon), 18.0); showDetails = true }
                },
                containerColor = if (car != null) CAR_GREEN else Color(0xFFBDBDBD),
                modifier = Modifier.size(52.dp),
            ) { Text("🚗", fontSize = 22.sp) }
            Spacer(Modifier.width(6.dp))
            // Current location
            SmallFloatingActionButton(
                onClick = {
                    if (locating) return@SmallFloatingActionButton
                    locating = true
                    scope.launch {
                        // 1) jump right away to the cached position
                        val quick = quickLocation(ctx)
                        if (quick != null) {
                            val p = GeoPoint(quick.latitude, quick.longitude)
                            myLocation = p; goTo(p, 18.0)
                        }
                        // 2) refine to a precise fix and slide the dot there
                        val precise = currentLocation(ctx)
                        locating = false
                        if (precise != null) {
                            val p = GeoPoint(precise.latitude, precise.longitude)
                            val moved = quick == null || Streets.metersBetween(quick.latitude, quick.longitude, p.latitude, p.longitude) > 15
                            myLocation = p
                            if (moved) goTo(p, 18.0)
                        } else if (quick == null) {
                            error = "No location fix. Check that location is on and allowed for CurbAlert."
                        }
                    }
                },
                containerColor = Color.White,
                modifier = Modifier.size(52.dp),
            ) {
                if (locating) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else Icon(Icons.Filled.LocationOn, "My location", tint = Color(0xFF1A73E8))
            }
            }
            if (suggestions.isNotEmpty() || searchMsg != null) {
                Spacer(Modifier.height(6.dp))
                Card(elevation = CardDefaults.cardElevation(6.dp)) {
                    Column {
                        searchMsg?.let { Text(it, Modifier.padding(14.dp)) }
                        suggestions.take(6).forEach { r ->
                            Text(
                                r.label,
                                Modifier.fillMaxWidth().clickable { pickResult(r) }.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                            HorizontalDivider()
                        }
                    }
                }
            }
        }

        // ---------- Compass (shown while a street is selected; the map never rotates, so north is up) ----------
        if (inspect != null && suggestions.isEmpty() && searchMsg == null) {
            Compass(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 84.dp, end = 14.dp))
        }

        // ---------- Bottom card: block inspector OR main controls ----------
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(10.dp)) {
            val ins = inspect
            if (ins != null) {
                BlockCard(
                    ins,
                    onClose = { inspect = null },
                    onPark = { park(ins.point.latitude, ins.point.longitude) },
                    onSave = { editing = Place(name = ins.label?.substringBefore(",") ?: "", iconKey = "star", lat = ins.point.latitude, lon = ins.point.longitude) },
                )
            } else {
                Card(elevation = CardDefaults.cardElevation(6.dp)) {
                    Column(Modifier.padding(14.dp)) {
                        Text(
                            if (car == null) "Tap any street to see its rules. Long-press to park or save a place."
                            else "⏱ Parked ${parkedFor(car!!.savedAtMillis, clock)}\n" + summaryLine(report, reportLoading),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (error != null) Text("⚠ $error", color = Color(0xFFB3261E), style = MaterialTheme.typography.bodySmall)
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            val pad = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                            Button(contentPadding = pad, onClick = {
                                scope.launch {
                                    val loc = currentLocation(ctx)
                                    if (loc == null) error = "No GPS fix. Allow location, or long-press the map."
                                    else park(loc.latitude, loc.longitude)
                                }
                            }) { Text("Park here") }
                            OutlinedButton(contentPadding = pad, onClick = { showPlaces = true }) { Text("Places") }
                            Spacer(Modifier.weight(1f))
                            IconButton(onClick = { showSettings = true }) { Icon(Icons.Filled.Settings, "Settings") }
                        }
                    }
                }
            }
        }
    }

    // ---------- Long-press menu ----------
    longPress?.let { p ->
        AlertDialog(
            onDismissRequest = { longPress = null },
            title = { Text("This spot") },
            text = {
                Column {
                    TextButton(onClick = { longPress = null; park(p.latitude, p.longitude) }) { Text("🚗  I parked here") }
                    TextButton(onClick = { longPress = null; editing = Place(name = "", iconKey = "star", lat = p.latitude, lon = p.longitude) }) { Text("📍  Save as a place") }
                    TextButton(onClick = { longPress = null; inspectAt(p) }) { Text("🧹  Street rules here") }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { longPress = null }) { Text("Cancel") } },
        )
    }

    // ---------- Place editor ----------
    editing?.let { pl ->
        PlaceEditor(
            initial = pl,
            isNew = places.none { it.id == pl.id },
            onDismiss = { editing = null },
            onSave = { saved ->
                savePlaces(places.filter { it.id != saved.id } + saved)
                editing = null
                focusedPlaceId = saved.id
                inspect = null
                goTo(GeoPoint(saved.lat, saved.lon), 18.5)
            },
        )
    }

    // ---------- Places list ----------
    if (showPlaces) {
        ModalBottomSheet(onDismissRequest = { showPlaces = false }) {
            PlacesList(
                places = places, car = car,
                onGo = { pl -> showPlaces = false; focusedPlaceId = pl.id; inspect = null; goTo(GeoPoint(pl.lat, pl.lon), 18.5) },
                onGoCar = { showPlaces = false; car?.let { goTo(GeoPoint(it.lat, it.lon)) } },
                onEdit = { pl -> showPlaces = false; editing = pl },
                onDelete = { pl -> savePlaces(places.filter { it.id != pl.id }) },
            )
        }
    }

    // ---------- Car details ----------
    if (showDetails && car != null) {
        ModalBottomSheet(onDismissRequest = { showDetails = false }) {
            CarDetails(car!!, report, reportLoading, radius, onRefresh = { refresh() })
        }
    }

    // ---------- Settings ----------
    if (showSettings) {
        SettingsSheet(
            prefs = prefs, radius = radius,
            onRadius = { r -> if (r != radius) { radius = r; prefs.radiusFeet = r; refresh(); CheckWorker.runNow(ctx) } },
            onDismiss = { showSettings = false },
        )
    }

    // Pick up a spot saved by auto-detect while the app was in the background.
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                val saved = prefs.car
                if (saved != null && saved != car) {
                    car = saved; report = null
                    camera = CameraRequest(GeoPoint(saved.lat, saved.lon), 18.0)
                    refresh()
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
}

@Composable
private fun Compass(modifier: Modifier = Modifier) {
    Box(modifier.size(84.dp).shadow(6.dp, CircleShape).clip(CircleShape).background(Color.White), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(84.dp)) {
            val c = center; val r = size.minDimension / 2
            drawCircle(Color(0xFFE0E0E0), radius = r - 2.dp.toPx(), style = Stroke(width = 1.5.dp.toPx()))
            // tick marks for NE/SE/SW/NW
            for (k in 0 until 8) {
                val a = Math.toRadians(k * 45.0 - 90)
                val len = if (k % 2 == 0) 0f else 5.dp.toPx()
                if (len > 0) drawLine(Color(0xFFBDBDBD),
                    Offset(c.x + ((r - 4.dp.toPx()) * Math.cos(a)).toFloat(), c.y + ((r - 4.dp.toPx()) * Math.sin(a)).toFloat()),
                    Offset(c.x + ((r - 4.dp.toPx() - len) * Math.cos(a)).toFloat(), c.y + ((r - 4.dp.toPx() - len) * Math.sin(a)).toFloat()),
                    strokeWidth = 1.5.dp.toPx())
            }
            val w = 7.dp.toPx(); val needle = r * 0.48f
            val north = Path().apply { moveTo(c.x, c.y - needle); lineTo(c.x - w, c.y); lineTo(c.x + w, c.y); close() }
            val south = Path().apply { moveTo(c.x, c.y + needle); lineTo(c.x - w, c.y); lineTo(c.x + w, c.y); close() }
            drawPath(north, Color(0xFFD32F2F))
            drawPath(south, Color(0xFF9E9E9E))
            drawCircle(Color.White, radius = 2.5.dp.toPx(), center = c)
        }
        Text("N", Modifier.align(Alignment.TopCenter).padding(top = 3.dp), color = Color(0xFFD32F2F), fontWeight = FontWeight.Bold, fontSize = 13.sp)
        Text("S", Modifier.align(Alignment.BottomCenter).padding(bottom = 3.dp), fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Text("W", Modifier.align(Alignment.CenterStart).padding(start = 5.dp), fontWeight = FontWeight.Bold, fontSize = 12.sp)
        Text("E", Modifier.align(Alignment.CenterEnd).padding(end = 6.dp), fontWeight = FontWeight.Bold, fontSize = 12.sp)
    }
}

// =====================================================================
// Block inspector card + street diagram
// =====================================================================

// ---------- Verdicts: "can I park on this side, and until when?" ----------

private enum class Level { OK, SOON, NOW }

private data class Verdict(val level: Level, val text: String, val whenText: String)

/** Compact time: 8:30 AM -> "8:30", 10:00 AM -> "10", with AM/PM only where it changes. */
private fun compactRange(a: LocalTime, b: LocalTime): String {
    fun hm(t: LocalTime) = if (t.minute == 0) "${(t.hour + 11) % 12 + 1}" else "${(t.hour + 11) % 12 + 1}:%02d".format(t.minute)
    fun ap(t: LocalTime) = if (t.hour < 12) "AM" else "PM"
    return if (ap(a) == ap(b)) "${hm(a)}–${hm(b)} ${ap(b)}" else "${hm(a)} ${ap(a)}–${hm(b)} ${ap(b)}"
}

private fun relative(from: java.time.LocalDateTime, to: java.time.LocalDateTime): String {
    val mins = java.time.Duration.between(from, to).toMinutes()
    return when {
        mins < 60 -> "in $mins min"
        mins < 6 * 60 -> "in ${mins / 60} hr${if (mins / 60 > 1) "s" else ""}"
        to.toLocalDate() == from.toLocalDate() -> "today"
        to.toLocalDate() == from.toLocalDate().plusDays(1) -> "tomorrow"
        else -> "in ${java.time.temporal.ChronoUnit.DAYS.between(from.toLocalDate(), to.toLocalDate())} days"
    }
}

/** Earliest upcoming (or current) cleaning window for one side. */
private fun sideVerdict(s: SideRules?, now: java.time.LocalDateTime = java.time.LocalDateTime.now()): Verdict {
    if (s == null || s.rules.isEmpty()) return Verdict(Level.OK, "No street cleaning", "")
    var best: Pair<java.time.LocalDateTime, java.time.LocalDateTime>? = null
    for (r in s.rules) {
        val st = r.start ?: continue; val en = r.end ?: continue
        for (i in 0..14) {
            val d = now.toLocalDate().plusDays(i.toLong())
            if (d.dayOfWeek !in r.days || AspCalendar.isSuspended(d)) continue
            val ws = d.atTime(st); val we = d.atTime(en)
            if (we <= now) continue
            if (best == null || ws < best.first) best = ws to we
            break
        }
    }
    val b = best ?: return Verdict(Level.OK, s.rules.first().signText.take(60), "see sign")
    return when {
        b.first <= now -> Verdict(Level.NOW, "No parking until ${b.second.format(TF)}", "cleaning now")
        java.time.Duration.between(now, b.first).toHours() < 24 ->
            Verdict(Level.SOON, "OK until ${b.first.format(DateTimeFormatter.ofPattern("EEE h:mm a"))}", relative(now, b.first))
        else -> Verdict(Level.OK, "OK until ${b.first.format(DateTimeFormatter.ofPattern("EEE h:mm a"))}", relative(now, b.first))
    }
}

/** Sides to show for this block, in reading order (W→E or N→S), including sides with no cleaning. */
private fun displaySides(b: BlockInfo): List<Pair<String, SideRules?>> =
    (if (b.runsNorthSouth) listOf("W", "E") else listOf("N", "S")).map { l -> l to b.sides.firstOrNull { it.side == l } }
        .let { pairs -> if (pairs.all { it.second == null } && b.sides.isNotEmpty()) b.sides.map { it.side to it } else pairs }

private fun sideColor(b: BlockInfo, letter: String): Color {
    val i = b.sides.indexOfFirst { it.side == letter }
    return if (i >= 0) SIDE_COLORS[i % 2] else Color(0xFFBDBDBD)
}

/** Short label for a curb, used on the map: "Wed 8:30–10 AM". */
fun curbLabel(s: SideRules): String {
    val r = s.rules.firstOrNull() ?: return ""
    val days = r.days.sortedBy { it.value }.joinToString("/") { it.name.take(3).lowercase().replaceFirstChar { c -> c.uppercase() } }
    val time = if (r.start != null && r.end != null) compactRange(r.start, r.end) else ""
    return listOf(days, time).filter { it.isNotBlank() }.joinToString(" ") + if (s.rules.size > 1) " +${s.rules.size - 1}" else ""
}

private fun activeClosure(b: BlockInfo, now: java.time.LocalDateTime = java.time.LocalDateTime.now()) =
    b.restrictions.firstOrNull { (it.start ?: java.time.LocalDateTime.MIN) <= now && (it.end ?: java.time.LocalDateTime.MAX) >= now }

@Composable
private fun StatusChip(b: BlockInfo) {
    val verdicts = displaySides(b).map { sideVerdict(it.second) }
    val (bg, fg, text) = when {
        activeClosure(b) != null -> Triple(Color(0xFFFDECEA), Color(0xFFB3261E), "Street work permit active")
        verdicts.isNotEmpty() && verdicts.all { it.level == Level.NOW } -> Triple(Color(0xFFFDECEA), Color(0xFFB3261E), "No parking now")
        verdicts.any { it.level == Level.NOW } -> Triple(Color(0xFFFFF3E0), Color(0xFF8A4B00), "Cleaning now on one side")
        verdicts.any { it.level == Level.SOON } -> Triple(Color(0xFFFFF3E0), Color(0xFF8A4B00), "Cleaning within 24 hrs")
        b.sides.isEmpty() -> Triple(Color(0xFFE8F5E9), Color(0xFF1B5E20), "No street cleaning")
        else -> Triple(Color(0xFFE8F5E9), Color(0xFF1B5E20), "OK to park now")
    }
    Box(Modifier.clip(RoundedCornerShape(8.dp)).background(bg).padding(horizontal = 10.dp, vertical = 4.dp)) {
        Text(text, color = fg, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun VerdictRows(b: BlockInfo) {
    displaySides(b).forEach { (letter, side) ->
        val v = sideVerdict(side)
        HorizontalDivider(color = Color(0x14000000))
        Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(12.dp).clip(CircleShape).background(sideColor(b, letter)))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    "${NycRepository.sideName(letter)?.replaceFirstChar { it.uppercase() } ?: letter} side",
                    fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                )
                Text(
                    v.text, fontSize = 14.sp,
                    color = when (v.level) { Level.NOW -> Color(0xFFB3261E); Level.SOON -> Color(0xFF8A4B00); else -> Color(0xFF424242) },
                )
            }
            if (v.whenText.isNotBlank()) Text(v.whenText, fontSize = 12.sp, color = Color.Gray)
        }
    }
}

@Composable
private fun BlockCard(ins: Inspect, onClose: () -> Unit, onPark: () -> Unit, onSave: () -> Unit) {
    var expanded by remember(ins.point) { mutableStateOf(false) }
    var closureOpen by remember(ins.point) { mutableStateOf(false) }
    val dragModifier = Modifier.pointerInput(Unit) {
        var total = 0f
        detectVerticalDragGestures(
            onDragStart = { total = 0f },
            onVerticalDrag = { _, dy -> total += dy },
            onDragEnd = { if (total < -40) expanded = true else if (total > 40) { if (expanded) expanded = false else onClose() } },
        )
    }
    Card(elevation = CardDefaults.cardElevation(8.dp), shape = RoundedCornerShape(18.dp)) {
        Column(
            Modifier.heightIn(max = if (expanded) 560.dp else 340.dp)
                .verticalScroll(rememberScrollState()).padding(horizontal = 14.dp).padding(bottom = 12.dp),
        ) {
            // drag handle (tap to toggle)
            Box(Modifier.fillMaxWidth().then(dragModifier).clickable { expanded = !expanded }.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.width(36.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0x33000000)))
            }
            // header: street + small action icons (also draggable)
            Row(Modifier.then(dragModifier), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    val b = ins.block
                    Text(
                        when { ins.loading -> "Checking this block…"; b != null -> b.street; else -> "No street signs here" },
                        fontSize = 18.sp, fontWeight = FontWeight.Bold,
                    )
                    Text(
                        b?.let { "${it.fromStreet} – ${it.toStreet}" } ?: ins.label ?: "",
                        fontSize = 13.sp, color = Color.Gray, maxLines = 1,
                    )
                }
                IconButton(onClick = onPark) { Text("🚗", fontSize = 20.sp) }
                IconButton(onClick = onSave) { Icon(Icons.Filled.Star, "Save as place", tint = Color(0xFFFFB300)) }
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Close") }
            }
            if (ins.loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(vertical = 8.dp))
            ins.error?.let { Text("⚠ $it", color = Color(0xFFB3261E)) }
            if (!ins.loading && ins.block == null && ins.error == null) {
                Text("Tap right on a street, mid-block near the curb.", style = MaterialTheme.typography.bodyMedium)
            }
            ins.block?.let { b ->
                Spacer(Modifier.height(6.dp))
                StatusChip(b)
                Spacer(Modifier.height(6.dp))
                VerdictRows(b)
                // closure line only when there is one
                if (b.restrictions.isNotEmpty()) {
                    val first = activeClosure(b) ?: b.restrictions.first()
                    val active = activeClosure(b) != null
                    Spacer(Modifier.height(4.dp))
                    Row(
                        Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0xFFFDECEA))
                            .clickable { closureOpen = !closureOpen }.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("🚧", fontSize = 14.sp)
                        Spacer(Modifier.width(8.dp))
                        Text(
                            (if (active) "${first.kind.label} until " else "${first.kind.label} from ${first.start?.format(DF) ?: "?"} to ") +
                                (first.end?.format(DF) ?: "?") + if (b.restrictions.size > 1) "  (+${b.restrictions.size - 1} more)" else "",
                            color = Color(0xFFB3261E), fontSize = 13.sp, modifier = Modifier.weight(1f),
                        )
                        Text(if (closureOpen) "▲" else "▼", color = Color(0xFFB3261E), fontSize = 11.sp)
                    }
                    if (closureOpen) b.restrictions.forEach { RestrictionRow(it) }
                }
                // more details (swipe up / tap)
                TextButton(onClick = { expanded = !expanded }, contentPadding = PaddingValues(0.dp)) {
                    Text(if (expanded) "Less" else "More details", fontSize = 13.sp)
                }
                if (expanded) {
                    StreetDiagram(b)
                    Spacer(Modifier.height(10.dp))
                    Text("Posted signs", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    b.sides.forEach { s ->
                        s.rules.forEach { r ->
                            Text(
                                "${NycRepository.sideName(s.side)?.replaceFirstChar { it.uppercase() }} side: ${r.signText}",
                                fontSize = 12.sp, color = Color.Gray, modifier = Modifier.padding(vertical = 2.dp),
                            )
                        }
                    }
                    if (b.sides.isEmpty()) Text("No broom (street cleaning) signs on this block.", fontSize = 12.sp, color = Color.Gray)
                    ins.label?.let { Spacer(Modifier.height(6.dp)); Text("Searched: $it", fontSize = 12.sp, color = Color.Gray) }
                }
            }
        }
    }
}

@Composable
private fun SideRow(s: SideRules, color: Color) {
    Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.Top) {
        Box(Modifier.padding(top = 4.dp).size(14.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(8.dp))
        Column {
            Text("${NycRepository.sideName(s.side)?.replaceFirstChar { it.uppercase() }} side", fontWeight = FontWeight.Bold, color = color)
            s.rules.forEach { r ->
                Text(ruleText(r), style = MaterialTheme.typography.bodyMedium)
                nextCleaning(r)?.let { Text("Next: ${it.format(DF)}", style = MaterialTheme.typography.bodySmall, color = Color.Gray) }
            }
        }
    }
}

private fun ruleText(r: CleaningRule): String {
    val days = r.days.sortedBy { it.value }.joinToString(", ") {
        it.name.take(3).lowercase().replaceFirstChar { c -> c.uppercase() }
    }
    val time = if (r.start != null && r.end != null) "${r.start.format(TF)}–${r.end.format(TF)}" else ""
    return listOf(days, time).filter { it.isNotBlank() }.joinToString("  ").ifBlank { r.signText }
}

private fun shortRule(s: SideRules?): String =
    s?.rules?.joinToString("\n") { ruleText(it) } ?: "No cleaning"

/**
 * Top-down sketch of the block: the street drawn the way it runs, each curb in its side's color,
 * the rule written next to that curb, and the cross streets at each end.
 */
@Composable
private fun StreetDiagram(b: BlockInfo) {
    fun colorOf(side: String): Color {
        val i = b.sides.indexOfFirst { it.side == side }
        return if (i >= 0) SIDE_COLORS[i % 2] else Color(0xFFBDBDBD)
    }
    fun side(letter: String) = b.sides.firstOrNull { it.side == letter }
    val road = Color(0xFF616161)
    val labelStyle = MaterialTheme.typography.labelSmall

    if (b.runsNorthSouth) {
        // North at top. Which cross street is north?
        val fromIsNorth = (b.fromEnd?.lat ?: 1.0) >= (b.toEnd?.lat ?: 0.0)
        val top = if (fromIsNorth) b.fromStreet else b.toStreet
        val bottom = if (fromIsNorth) b.toStreet else b.fromStreet
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Text("↑ N   $top", style = labelStyle, color = Color.Gray)
            Row(Modifier.fillMaxWidth().height(120.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(shortRule(side("W")), Modifier.weight(1f).padding(end = 8.dp), textAlign = TextAlign.End,
                    color = colorOf("W"), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Row(Modifier.fillMaxHeight()) {
                    Box(Modifier.fillMaxHeight().width(8.dp).background(colorOf("W")))
                    Box(Modifier.fillMaxHeight().width(56.dp).background(road), contentAlignment = Alignment.Center) {
                        Text(b.street, color = Color.White, fontSize = 10.sp, textAlign = TextAlign.Center, lineHeight = 11.sp)
                    }
                    Box(Modifier.fillMaxHeight().width(8.dp).background(colorOf("E")))
                }
                Text(shortRule(side("E")), Modifier.weight(1f).padding(start = 8.dp),
                    color = colorOf("E"), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            }
            Text(bottom, style = labelStyle, color = Color.Gray)
            Row(Modifier.fillMaxWidth()) {
                Text("West side", Modifier.weight(1f), textAlign = TextAlign.End, style = labelStyle, color = colorOf("W"))
                Spacer(Modifier.width(72.dp))
                Text("East side", Modifier.weight(1f), style = labelStyle, color = colorOf("E"))
            }
        }
    } else {
        // West at left. Which cross street is west?
        val fromIsWest = (b.fromEnd?.lon ?: 0.0) <= (b.toEnd?.lon ?: 1.0)
        val left = if (fromIsWest) b.fromStreet else b.toStreet
        val right = if (fromIsWest) b.toStreet else b.fromStreet
        Column(Modifier.fillMaxWidth()) {
            Text("North side:  " + shortRule(side("N")), color = colorOf("N"), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Spacer(Modifier.height(4.dp))
            Box(Modifier.fillMaxWidth().height(8.dp).background(colorOf("N")))
            Box(Modifier.fillMaxWidth().height(44.dp).background(road).padding(horizontal = 8.dp)) {
                Text(left, Modifier.align(Alignment.CenterStart), color = Color(0xFFE0E0E0), fontSize = 10.sp)
                Text(b.street, Modifier.align(Alignment.Center), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                Text(right, Modifier.align(Alignment.CenterEnd), color = Color(0xFFE0E0E0), fontSize = 10.sp)
            }
            Box(Modifier.fillMaxWidth().height(8.dp).background(colorOf("S")))
            Spacer(Modifier.height(4.dp))
            Text("South side:  " + shortRule(side("S")), color = colorOf("S"), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text("↑ N", style = labelStyle, color = Color.Gray)
        }
    }
}

@Composable
private fun RestrictionRow(t: TempRestriction) {
    Column(Modifier.padding(vertical = 5.dp)) {
        Text(t.kind.label + if (t.approximate) " · nearby block" else "", fontWeight = FontWeight.SemiBold)
        Text(t.location)
        Text(listOfNotNull(t.start?.format(DTF), t.end?.format(DTF)).joinToString(" → "), style = MaterialTheme.typography.bodySmall)
        if (t.title.isNotBlank()) Text(t.title, style = MaterialTheme.typography.bodySmall, color = Color.Gray)
    }
}

// =====================================================================
// Places
// =====================================================================

@Composable
private fun IconBadge(icon: PlaceIcon, size: Int = 40, selected: Boolean = false) {
    Box(
        Modifier.size(size.dp).clip(CircleShape).background(Color(icon.color))
            .then(if (selected) Modifier.border(3.dp, Color.Black, CircleShape) else Modifier.border(2.dp, Color.White, CircleShape)),
        contentAlignment = Alignment.Center,
    ) { Text(icon.emoji, fontSize = (size * 0.5).sp) }
}

@Composable
private fun PlaceEditor(initial: Place, isNew: Boolean, onDismiss: () -> Unit, onSave: (Place) -> Unit) {
    var name by remember { mutableStateOf(initial.name) }
    var icon by remember { mutableStateOf(initial.iconKey) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (isNew) "Save place" else "Edit place") },
        text = {
            Column {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name (e.g. Home, Mom & Dad's)") }, singleLine = true)
                Spacer(Modifier.height(12.dp))
                Text("Icon", style = MaterialTheme.typography.labelLarge)
                LazyVerticalGrid(GridCells.Adaptive(52.dp), Modifier.height(230.dp).padding(top = 6.dp)) {
                    items(PlaceIcons.all) { pi ->
                        Box(Modifier.padding(5.dp).clickable { icon = pi.key }, contentAlignment = Alignment.Center) {
                            IconBadge(pi, 42, selected = pi.key == icon)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = { onSave(initial.copy(name = name.trim(), iconKey = icon)) }) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun PlacesList(
    places: List<Place>, car: CarSpot?,
    onGo: (Place) -> Unit, onGoCar: () -> Unit, onEdit: (Place) -> Unit, onDelete: (Place) -> Unit,
) {
    var confirmDelete by remember { mutableStateOf<Place?>(null) }
    LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
        item {
            Text("Points of interest", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            Text("Add one by long-pressing the map, or search an address and tap \"Save as place\".",
                style = MaterialTheme.typography.bodySmall, color = Color.Gray)
            Spacer(Modifier.height(8.dp))
        }
        if (car != null) item {
            Row(Modifier.fillMaxWidth().clickable { onGoCar() }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(40.dp).clip(CircleShape).background(CAR_GREEN), contentAlignment = Alignment.Center) { Text("🚗", fontSize = 20.sp) }
                Spacer(Modifier.width(12.dp))
                Text("My car", Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            }
            HorizontalDivider()
        }
        if (places.isEmpty()) item { Text("No places saved yet.", Modifier.padding(vertical = 16.dp)) }
        items(places.sortedBy { it.name.lowercase() }, key = { it.id }) { pl ->
            Row(Modifier.fillMaxWidth().clickable { onGo(pl) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconBadge(PlaceIcons.byKey(pl.iconKey))
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(pl.name, fontWeight = FontWeight.SemiBold)
                    car?.let {
                        val miles = Streets.metersBetween(it.lat, it.lon, pl.lat, pl.lon) / 1609.34
                        Text("%.1f mi from car".format(miles), style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                    }
                }
                IconButton(onClick = { onEdit(pl) }) { Icon(Icons.Filled.Edit, "Edit") }
                IconButton(onClick = { confirmDelete = pl }) { Icon(Icons.Filled.Delete, "Delete") }
            }
            HorizontalDivider()
        }
    }
    confirmDelete?.let { pl ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            title = { Text("Delete \"${pl.name}\"?") },
            confirmButton = { TextButton(onClick = { onDelete(pl); confirmDelete = null }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancel") } },
        )
    }
}

// =====================================================================
// Car details sheet
// =====================================================================

private fun summaryLine(r: SpotReport?, loading: Boolean): String {
    if (loading && r == null) return "Checking your block…"
    if (r == null) return "Tap My car to check your block."
    val next = r.cleaning.mapNotNull { rule -> nextCleaning(rule)?.let { it to rule } }.minByOrNull { it.first }
    val cleaning = next?.let { (d, rule) ->
        "🚗 Next street cleaning: ${d.format(DF)}${rule.start?.let { " at ${it.format(TF)}" } ?: ""}" +
            (rule.side?.let { " ($it side)" } ?: "")
    } ?: "🚗 No street cleaning on your car's block."
    val n = r.restrictions.size
    return cleaning + if (n > 0) "\n⚠ $n closure/permit${if (n > 1) "s" else ""} nearby" else "\nNo closures or permits nearby."
}

/** "2 days 5 hours", "3 hours 12 min", "just now". */
fun parkedFor(sinceMillis: Long, now: Long = System.currentTimeMillis()): String {
    val mins = ((now - sinceMillis) / 60_000).coerceAtLeast(0)
    val days = mins / (60 * 24); val hours = (mins / 60) % 24; val m = mins % 60
    fun plural(n: Long, w: String) = "$n $w${if (n == 1L) "" else "s"}"
    return when {
        mins < 1 -> "just now"
        days > 0 -> plural(days, "day") + if (hours > 0) " " + plural(hours, "hour") else ""
        hours > 0 -> plural(hours, "hour") + if (m > 0) " $m min" else ""
        else -> "$m min"
    }.let { if (it == "just now") it else "for $it" }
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
private fun CarDetails(car: CarSpot, r: SpotReport?, loading: Boolean, radius: Int, onRefresh: () -> Unit) {
    // Re-render every 30 s so "parked for" stays current while the sheet is open.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
    LazyColumn(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 32.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("🚗 Your car", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                if (loading) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                else TextButton(onClick = onRefresh) { Text("Refresh") }
            }
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFE8F5E9)), modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Column(Modifier.padding(12.dp)) {
                    Text("⏱ Parked ${parkedFor(car.savedAtMillis, now)}", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = CAR_GREEN)
                    Text("since " + java.time.Instant.ofEpochMilli(car.savedAtMillis)
                        .atZone(java.time.ZoneId.systemDefault())
                        .format(DateTimeFormatter.ofPattern("EEE MMM d, h:mm a")),
                        style = MaterialTheme.typography.bodySmall, color = Color.Gray)
                }
            }
            val b = r?.block
            when {
                r == null -> Text("Loading…")
                b == null -> Text("No street signs found right next to the car. Check the posted signs.")
                else -> {
                    Text("${b.street}, ${b.fromStreet} – ${b.toStreet}", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    StatusChip(b)
                    Spacer(Modifier.height(4.dp))
                    VerdictRows(b)
                    Spacer(Modifier.height(10.dp))
                    StreetDiagram(b)
                }
            }
            Spacer(Modifier.height(16.dp))
            Text("Closures, film shoots & events (within $radius ft)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        }
        val temp = r?.restrictions.orEmpty()
        if (temp.isEmpty()) item { Text(if (r == null) "Loading…" else "Nothing scheduled nearby right now.") }
        items(temp) { RestrictionRow(it) }
        item {
            Spacer(Modifier.height(12.dp))
            Text(
                "Data: NYC Open Data. Always read the posted signs — city data can lag or miss temporary signs.",
                style = MaterialTheme.typography.bodySmall, color = Color.Gray,
            )
        }
    }
}

// =====================================================================
// Map
// =====================================================================

private class MapMemory { var lastCameraNonce = 0L; var lastFocused: String? = null }

@Composable
private fun CarMap(
    car: CarSpot?, radiusFeet: Int, places: List<Place>, focusedPlaceId: String?,
    inspect: Inspect?, camera: CameraRequest?, myLocation: GeoPoint?,
    onTap: (Double, Double) -> Unit, onLongPress: (Double, Double) -> Unit,
    onCarTap: () -> Unit, onPlaceTap: (Place) -> Unit,
) {
    val ctx = LocalContext.current
    val tap by rememberUpdatedState(onTap)
    val longPress by rememberUpdatedState(onLongPress)
    val carTap by rememberUpdatedState(onCarTap)
    val placeTap by rememberUpdatedState(onPlaceTap)
    val memory = remember { MapMemory() }
    val eventsOverlay = remember {
        MapEventsOverlay(object : MapEventsReceiver {
            override fun singleTapConfirmedHelper(p: GeoPoint?): Boolean {
                p?.let { tap(it.latitude, it.longitude) }; return true
            }
            override fun longPressHelper(p: GeoPoint?): Boolean {
                p?.let { longPress(it.latitude, it.longitude) }; return true
            }
        })
    }
    val mapView = remember {
        MapView(ctx).apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.NEVER)
            controller.setZoom(if (car != null) 17.5 else 12.0)
            controller.setCenter(car?.let { GeoPoint(it.lat, it.lon) } ?: QUEENS_CENTER)
        }
    }
    DisposableEffect(Unit) {
        mapView.onResume()
        onDispose { mapView.onPause(); mapView.onDetach() }
    }
    AndroidView(factory = { mapView }, modifier = Modifier.fillMaxSize(), update = { mv ->
        val keep = mutableListOf<Overlay>(eventsOverlay) // tap handler stays at the bottom
        mv.overlays.clear()
        mv.overlays.addAll(keep)

        // Block highlight: each curb drawn as its own line parallel to the street,
        // pushed out to its side so the two colors never overlap. Closures in red.
        inspect?.block?.let { b ->
            curbLines(b).forEach { (idx, pts) ->
                // label pill a bit outside the curb line, at its middle
                val side = b.sides[idx]
                val label = curbLabel(side)
                if (label.isNotBlank() && pts.size == 2) {
                    val mid = GeoPoint((pts[0].latitude + pts[1].latitude) / 2, (pts[0].longitude + pts[1].longitude) / 2)
                    labelPoint(b, idx, mid)?.let { lp ->
                        mv.overlays.add(Marker(mv).apply {
                            position = lp
                            icon = MapIcons.label(ctx, label, SIDE_COLORS[idx % 2].toArgbInt())
                            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                            setInfoWindow(null)
                            setOnMarkerClickListener { _, _ -> false }
                        })
                    }
                }
                mv.overlays.add(Polyline(mv).apply {
                    setPoints(pts)
                    outlinePaint.color = SIDE_COLORS[idx % 2].toArgbInt(); outlinePaint.strokeWidth = 10f
                    outlinePaint.strokeCap = android.graphics.Paint.Cap.ROUND
                    setInfoWindow(null); setOnClickListener { _, _, _ -> false }
                })
            }
            b.closureLines.forEach { line ->
                if (line.size >= 2) mv.overlays.add(Polyline(mv).apply {
                    setPoints(line.map { GeoPoint(it.lat, it.lon) })
                    outlinePaint.color = CLOSURE_RED.toArgbInt(); outlinePaint.strokeWidth = 18f
                    outlinePaint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(30f, 18f), 0f)
                    setInfoWindow(null); setOnClickListener { _, _, _ -> false }
                })
                else line.firstOrNull()?.let { mv.overlays.add(dot(mv, it, CLOSURE_RED.toArgbInt(), 9.0)) }
            }
        }
        // Tapped / searched spot
        inspect?.let { ins ->
            mv.overlays.add(Marker(mv).apply {
                position = ins.point
                icon = if (ins.label != null) MapIcons.star(ctx) else MapIcons.searchPin(ctx)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                setInfoWindow(null)
                setOnMarkerClickListener { _, _ -> true }
            })
        }
        // "You are here" blue dot (from the location button)
        myLocation?.let { p ->
            mv.overlays.add(Marker(mv).apply {
                position = p
                icon = MapIcons.blueDot(ctx)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                setInfoWindow(null)
                setOnMarkerClickListener { _, _ -> true }
            })
        }
        // Car + alert radius
        car?.let { c ->
            val pt = GeoPoint(c.lat, c.lon)
            mv.overlays.add(Polygon(mv).apply {
                setPoints(Polygon.pointsAsCircle(pt, radiusFeet / 3.28))
                fillPaint.color = 0x1A1F6F5C
                outlinePaint.color = 0x991F6F5C.toInt(); outlinePaint.strokeWidth = 3f
                setOnClickListener { _, _, _ -> false }
                setInfoWindow(null)
            })
            mv.overlays.add(Marker(mv).apply {
                position = pt
                icon = ContextCompat.getDrawable(ctx, R.drawable.ic_car_marker)
                setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                setInfoWindow(null)
                setOnMarkerClickListener { _, _ -> carTap(); true }
            })
        }
        // Points of interest
        places.forEach { pl ->
            val (dr, anchorV) = MapIcons.place(ctx, PlaceIcons.byKey(pl.iconKey), pl.name)
            mv.overlays.add(Marker(mv).apply {
                position = GeoPoint(pl.lat, pl.lon)
                icon = dr
                setAnchor(Marker.ANCHOR_CENTER, anchorV)
                setInfoWindow(null)
                setOnMarkerClickListener { _, _ -> placeTap(pl); true }
            })
        }

        camera?.let {
            if (it.nonce != memory.lastCameraNonce) {
                memory.lastCameraNonce = it.nonce
                mv.controller.animateTo(it.point, it.zoom, 700L)
            }
        }
        mv.invalidate()
    })
}

/** Push the curb label further out from the street than the line itself, so it doesn't cover it. */
private fun labelPoint(b: BlockInfo, idx: Int, mid: GeoPoint): GeoPoint? {
    val lines = curbLines(b, offsetM = 7.0)
    val far = curbLines(b, offsetM = 20.0)
    val near = lines.firstOrNull { it.first == idx }?.second ?: return null
    val out = far.firstOrNull { it.first == idx }?.second ?: return null
    val dLat = (out[0].latitude - near[0].latitude); val dLon = (out[0].longitude - near[0].longitude)
    return GeoPoint(mid.latitude + dLat, mid.longitude + dLon)
}

/**
 * One straight line per curb: fit the street's direction through all the block's broom signs,
 * then draw each side parallel to it, offset toward that side. Returns (side index, points).
 */
private fun curbLines(b: BlockInfo, offsetM: Double = 7.0): List<Pair<Int, List<GeoPoint>>> {
    val all = b.sides.flatMap { it.signPoints }
    if (all.size < 2) return emptyList()
    val lat0 = all.map { it.lat }.average(); val lon0 = all.map { it.lon }.average()
    val kx = 111_320.0 * Math.cos(Math.toRadians(lat0)); val ky = 110_540.0
    fun toXY(p: LatLon) = (p.lon - lon0) * kx to (p.lat - lat0) * ky
    fun toGeo(x: Double, y: Double) = GeoPoint(lat0 + y / ky, lon0 + x / kx)
    val pts = all.map(::toXY)
    // Principal direction of the sign cloud = direction the street runs.
    var sxx = 0.0; var syy = 0.0; var sxy = 0.0
    pts.forEach { (x, y) -> sxx += x * x; syy += y * y; sxy += x * y }
    var angle = 0.5 * Math.atan2(2 * sxy, sxx - syy)
    if (sxx + syy < 25.0) angle = if (b.runsNorthSouth) Math.PI / 2 else 0.0 // signs too bunched up: fall back
    val ux = Math.cos(angle); val uy = Math.sin(angle)      // along the street
    var nx = -uy; var ny = ux                                // across the street
    val proj = pts.map { (x, y) -> x * ux + y * uy }
    val tMin = proj.min() - 5; val tMax = proj.max() + 5
    return b.sides.mapIndexedNotNull { i, s ->
        if (s.signPoints.isEmpty()) return@mapIndexedNotNull null
        // Which way is "out" for this side: use the compass letter, else where its signs sit.
        val want = when (s.side) { "E" -> 1.0 to 0.0; "W" -> -1.0 to 0.0; "N" -> 0.0 to 1.0; "S" -> 0.0 to -1.0; else -> null }
        val dir = want?.let { (wx, wy) -> if (nx * wx + ny * wy >= 0) 1.0 else -1.0 }
            ?: s.signPoints.map(::toXY).map { (x, y) -> x * nx + y * ny }.average().let { if (it >= 0) 1.0 else -1.0 }
        val ox = nx * offsetM * dir; val oy = ny * offsetM * dir
        i to listOf(toGeo(ux * tMin + ox, uy * tMin + oy), toGeo(ux * tMax + ox, uy * tMax + oy))
    }
}

private fun dot(mv: MapView, p: LatLon, color: Int, radiusM: Double) = Polygon(mv).apply {
    setPoints(Polygon.pointsAsCircle(GeoPoint(p.lat, p.lon), radiusM))
    fillPaint.color = color
    outlinePaint.color = android.graphics.Color.WHITE; outlinePaint.strokeWidth = 2f
    setOnClickListener { _, _, _ -> false }
    setInfoWindow(null)
}

private fun Color.toArgbInt(): Int = android.graphics.Color.argb(
    (alpha * 255).toInt(), (red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt(),
)

private fun hasLocationPermission(ctx: Context) =
    ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

/** Instant: the phone's cached position (Wi-Fi / cell / other apps' GPS), via Google fused location. */
@SuppressLint("MissingPermission")
private suspend fun quickLocation(ctx: Context): Location? {
    if (!hasLocationPermission(ctx)) return null
    val fused = com.google.android.gms.location.LocationServices.getFusedLocationProviderClient(ctx)
    return suspendCancellableCoroutine { cont ->
        fused.lastLocation.addOnSuccessListener { cont.resume(it) }.addOnFailureListener { cont.resume(null) }
    }
}

/** Precise fix (usually 1–5 s with fused location), falling back to the cached one after 15 s. */
@SuppressLint("MissingPermission")
private suspend fun currentLocation(ctx: Context): Location? {
    if (!hasLocationPermission(ctx)) return null
    val fused = com.google.android.gms.location.LocationServices.getFusedLocationProviderClient(ctx)
    val cts = com.google.android.gms.tasks.CancellationTokenSource()
    val fresh = kotlinx.coroutines.withTimeoutOrNull(15_000) {
        suspendCancellableCoroutine<Location?> { cont ->
            fused.getCurrentLocation(com.google.android.gms.location.Priority.PRIORITY_HIGH_ACCURACY, cts.token)
                .addOnSuccessListener { cont.resume(it) }
                .addOnFailureListener { cont.resume(null) }
            cont.invokeOnCancellation { cts.cancel() }
        }
    }
    return fresh ?: quickLocation(ctx)
}
