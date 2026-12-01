package com.curbalert.app.data

import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Everything the app knows about a spot, pulled from NYC Open Data.
 * Field names below were checked against the live datasets (Dec 2026).
 */
object NycRepository {
    private const val SIGNS = "nfid-uabd"            // Parking Regulation Locations and Signs
    private const val CLOSURES_BLOCK = "i6b5-j7bu"   // Street Closures due to construction, by block
    private const val CLOSURES_INT = "478a-yykk"     // Street Closures due to construction, by intersection
    private const val EVENTS = "tvpp-9vvx"           // NYC Permitted Event Information
    private const val FILM = "tg4x-b46p"             // Film Permits
    private const val MOME = "Mayor's Office of Media & Entertainment"

    /** How far from a tap (or the car) we look for the nearest sign to decide which block it is. */
    private const val BLOCK_PICK_RADIUS_FT = 160.0
    /** Closures within this distance of the tap count as "on this block". */
    private const val BLOCK_CLOSURE_RADIUS_M = 70

    private var aspRefreshedOn: LocalDate? = null

    private fun refreshAsp() {
        if (aspRefreshedOn != LocalDate.now()) {
            AspCalendar.refresh(); aspRefreshedOn = LocalDate.now()
        }
    }

    private val enabledBoroughs get() = Borough.entries.filter { it.enabled }

    // =====================================================================
    // Car report: the car's block + everything within the alert radius
    // =====================================================================

    fun report(car: CarSpot, radiusFeet: Int): SpotReport {
        val errors = mutableListOf<String>()
        refreshAsp()
        val (x, y) = StatePlane.fromLatLon(car.lat, car.lon)

        val block = runCatching { blockInfo(car.lat, car.lon, includeRestrictions = false) }
            .onFailure { errors += "Street cleaning: ${it.message}" }.getOrNull()

        val nearby = runCatching { nearbyStreetNames(x, y, radiusFeet.toDouble()) }
            .onFailure { errors += "Nearby streets: ${it.message}" }.getOrNull()

        val restrictions = mutableListOf<TempRestriction>()
        runCatching { restrictions += closuresNear(car.lat, car.lon, (radiusFeet * 0.3048).toInt()).map { it.first } }
            .onFailure { errors += "Closures: ${it.message}" }
        if (nearby != null) {
            runCatching { restrictions += events(nearby) }.onFailure { errors += "Events: ${it.message}" }
            runCatching { restrictions += film(nearby) }.onFailure { errors += "Film permits: ${it.message}" }
        }

        return SpotReport(
            block = block,
            cleaning = block?.sides?.flatMap { it.rules }.orEmpty(),
            restrictions = restrictions.distinctBy { it.id }.sortedBy { it.start ?: LocalDateTime.MAX },
            carStreet = block?.let { "${it.street} (${it.fromStreet} – ${it.toStreet})" },
            errors = errors,
        )
    }

    // =====================================================================
    // Block info: tap a street -> rules on both sides + closures on it
    // =====================================================================

    /** Returns null when there are no DOT signs near the point (e.g. tapped inside a building lot or park). */
    fun blockInfo(lat: Double, lon: Double, includeRestrictions: Boolean = true): BlockInfo? {
        refreshAsp()
        val (x, y) = StatePlane.fromLatLon(lat, lon)
        val r = BLOCK_PICK_RADIUS_FT

        // 1) Nearest sign of any kind tells us which block (street + cross streets) was tapped.
        val near = Http.socrata(
            SIGNS, mapOf(
                "\$select" to "on_street,from_street,to_street,sign_x_coord,sign_y_coord",
                "\$where" to "record_type='Current' AND sign_x_coord between ${(x - r).toInt()} and ${(x + r).toInt()} " +
                    "AND sign_y_coord between ${(y - r).toInt()} and ${(y + r).toInt()}",
                "\$limit" to "500",
            ),
        )
        val nearest = near.minByOrNull { row ->
            val sx = row.optString("sign_x_coord").toDoubleOrNull() ?: Double.MAX_VALUE
            val sy = row.optString("sign_y_coord").toDoubleOrNull() ?: Double.MAX_VALUE
            hypot(sx - x, sy - y)
        } ?: return null
        val on = nearest.optString("on_street")
        val a = nearest.optString("from_street")
        val b = nearest.optString("to_street")

        // 2) Every current sign on that block (both orderings of the cross streets).
        fun esc(s: String) = s.replace("'", "''")
        val rows = Http.socrata(
            SIGNS, mapOf(
                "\$select" to "from_street,side_of_street,sign_description,sign_x_coord,sign_y_coord,distance_from_intersection",
                "\$where" to "record_type='Current' AND on_street='${esc(on)}' AND " +
                    "((from_street='${esc(a)}' AND to_street='${esc(b)}') OR (from_street='${esc(b)}' AND to_street='${esc(a)}'))",
                "\$limit" to "1000",
            ),
        )

        data class Sign(val side: String, val text: String, val x: Double, val y: Double, val fromIsA: Boolean, val dist: Double?)
        val signs = rows.mapNotNull { row ->
            Sign(
                side = row.optString("side_of_street").trim().uppercase(),
                text = row.optString("sign_description"),
                x = row.optString("sign_x_coord").toDoubleOrNull() ?: return@mapNotNull null,
                y = row.optString("sign_y_coord").toDoubleOrNull() ?: return@mapNotNull null,
                fromIsA = row.optString("from_street") == a,
                dist = row.optString("distance_from_intersection").toDoubleOrNull(),
            )
        }

        // 3) Broom signs grouped by side.
        val sides = signs.filter { SignParser.isStreetCleaning(it.text) && it.side.isNotBlank() }
            .groupBy { it.side }
            .map { (side, list) ->
                val rules = list.map { s ->
                    val (start, end) = SignParser.parseTimes(s.text)
                    CleaningRule(
                        signText = cleanSignText(s.text),
                        street = "${pretty(on)} (${pretty(a)} – ${pretty(b)})",
                        side = sideName(side),
                        days = SignParser.parseDays(s.text),
                        start = start, end = end,
                        distanceMeters = hypot(s.x - x, s.y - y) * 0.3048,
                    )
                }.distinctBy { it.signText }
                SideRules(
                    side = side,
                    rules = rules,
                    signPoints = list.sortedBy { it.x + it.y }.map { s ->
                        val (la, lo) = StatePlane.toLatLon(s.x, s.y); LatLon(la, lo)
                    },
                )
            }
            .sortedBy { "NSEW".indexOf(it.side.firstOrNull() ?: 'Z') }

        // 4) Which way does the street run? Signs on E/W curbs mean a north–south street.
        val sideLetters = signs.map { it.side }.toSet()
        val runsNS = when {
            sideLetters.any { it == "E" || it == "W" } -> true
            sideLetters.any { it == "N" || it == "S" } -> false
            else -> {
                val dx = (signs.maxOfOrNull { it.x } ?: 0.0) - (signs.minOfOrNull { it.x } ?: 0.0)
                val dy = (signs.maxOfOrNull { it.y } ?: 0.0) - (signs.minOfOrNull { it.y } ?: 0.0)
                dy >= dx
            }
        }

        // 5) Which end of the block is which cross street (signs measure distance from from_street).
        val measured = signs.filter { it.dist != null }
        fun endPoint(nearA: Boolean): LatLon? {
            val pts = measured.map { s -> Triple(s, if (s.fromIsA) s.dist!! else -s.dist!!, s) }
            if (pts.isEmpty()) return null
            val pick = if (nearA) pts.minBy { it.second } else pts.maxBy { it.second }
            val (la, lo) = StatePlane.toLatLon(pick.first.x, pick.first.y)
            return LatLon(la, lo)
        }

        // 6) Closures / events on this block.
        val restrictions = mutableListOf<TempRestriction>()
        val lines = mutableListOf<List<LatLon>>()
        if (includeRestrictions) {
            runCatching {
                closuresNear(lat, lon, BLOCK_CLOSURE_RADIUS_M).forEach { (res, geom) -> restrictions += res; lines += geom }
            }
            val blockNearby = Nearby(setOf(Streets.normalize(on)), setOf(Streets.normalize(a), Streets.normalize(b)))
            runCatching { restrictions += events(blockNearby) }
            runCatching { restrictions += film(blockNearby) }
        }

        return BlockInfo(
            street = pretty(on), fromStreet = pretty(a), toStreet = pretty(b),
            sides = sides,
            restrictions = restrictions.distinctBy { it.id }.sortedBy { it.start ?: LocalDateTime.MAX },
            closureLines = lines,
            runsNorthSouth = runsNS,
            fromEnd = endPoint(true), toEnd = endPoint(false),
        )
    }

    private fun cleanSignText(t: String) =
        t.replace(Regex("""\s*\(SUPERSEDES[^)]*\)"""), "")
            .replace(Regex("""<-+>|-+>|<-+"""), "") // arrows: <-> --> <--
            .replace(Regex("""\s+"""), " ").trim()

    fun sideName(s: String) = when (s.trim().uppercase()) {
        "N" -> "north"; "S" -> "south"; "E" -> "east"; "W" -> "west"; else -> null
    }

    // =====================================================================
    // Streets near the car (to match text-only locations like events)
    // =====================================================================

    private class Nearby(val onStreets: Set<String>, val allStreets: Set<String>)

    private fun nearbyStreetNames(x: Double, y: Double, r: Double): Nearby {
        val rows = Http.socrata(
            SIGNS, mapOf(
                "\$select" to "on_street,from_street,to_street",
                "\$where" to "record_type='Current' AND sign_x_coord between ${(x - r).toInt()} and ${(x + r).toInt()} " +
                    "AND sign_y_coord between ${(y - r).toInt()} and ${(y + r).toInt()}",
                "\$group" to "on_street,from_street,to_street",
                "\$limit" to "2000",
            ),
        )
        val on = rows.map { Streets.normalize(it.optString("on_street")) }.filter { it.isNotBlank() }.toSet()
        val all = on + rows.flatMap {
            listOf(Streets.normalize(it.optString("from_street")), Streets.normalize(it.optString("to_street")))
        }.filter { it.isNotBlank() }
        return Nearby(on, all.toSet())
    }

    /**
     * Location text like "34 AVENUE between 77 STREET and 78 STREET, 79 STREET between ..."
     * matches when one segment's street is a nearby street and one of its cross streets is too.
     */
    private fun matchingSegment(locationText: String, nearby: Nearby): String? {
        for (seg in locationText.split(",")) {
            val m = Regex("""(.+?)\s+between\s+(.+?)\s+and\s+(.+)""", RegexOption.IGNORE_CASE).find(seg.trim()) ?: continue
            val (street, a, b) = m.destructured
            if (Streets.normalize(street) in nearby.onStreets &&
                (Streets.normalize(a) in nearby.allStreets || Streets.normalize(b) in nearby.allStreets)
            ) return seg.trim()
        }
        return null
    }

    // =====================================================================
    // Construction closures (real map geometry)
    // =====================================================================

    private fun closuresNear(lat: Double, lon: Double, meters: Int): List<Pair<TempRestriction, List<LatLon>>> {
        val today = "${LocalDate.now()}T00:00:00"
        val where = "within_circle(the_geom, $lat, $lon, $meters) AND work_end_date >= '$today'"
        val block = Http.socrata(CLOSURES_BLOCK, mapOf("\$where" to where, "\$limit" to "200")).map { row ->
            TempRestriction(
                id = "cb:" + row.optString("uniqueid"),
                kind = AlertKind.CLOSURE,
                title = pretty(row.optString("purpose")),
                location = "${pretty(row.optString("onstreetname"))} between ${pretty(row.optString("fromstreetname"))} and ${pretty(row.optString("tostreetname"))}",
                start = ts(row, "work_start_date"), end = ts(row, "work_end_date"),
                approximate = false,
            ) to geometry(row)
        }
        val inter = Http.socrata(CLOSURES_INT, mapOf("\$where" to where, "\$limit" to "200")).map { row ->
            TempRestriction(
                id = "ci:" + row.optString("uniqueid"),
                kind = AlertKind.CLOSURE,
                title = pretty(row.optString("purpose")),
                location = "${pretty(row.optString("onstreetname"))} at ${pretty(row.optString("fromstreetname"))}",
                start = ts(row, "work_start_date"), end = ts(row, "work_end_date"),
                approximate = false,
            ) to geometry(row)
        }
        // The same permit often appears once per block; collapse identical location+dates.
        return (block + inter).distinctBy { Triple(it.first.location, it.first.start, it.first.end) }
    }

    /** the_geom as a list of points (MultiLineString flattened, or a single Point). */
    private fun geometry(row: JSONObject): List<LatLon> {
        val g = row.optJSONObject("the_geom") ?: return emptyList()
        val c = g.optJSONArray("coordinates") ?: return emptyList()
        val out = mutableListOf<LatLon>()
        when (g.optString("type")) {
            "Point" -> out += LatLon(c.getDouble(1), c.getDouble(0))
            "LineString" -> for (i in 0 until c.length()) c.getJSONArray(i).let { out += LatLon(it.getDouble(1), it.getDouble(0)) }
            "MultiLineString" -> for (i in 0 until c.length()) {
                val line = c.getJSONArray(i)
                for (j in 0 until line.length()) line.getJSONArray(j).let { out += LatLon(it.getDouble(1), it.getDouble(0)) }
            }
        }
        return out
    }

    // =====================================================================
    // Events (block parties, street fairs, long film shoots...)
    // =====================================================================

    private fun events(nearby: Nearby): List<TempRestriction> {
        val now = LocalDateTime.now()
        val today = "${LocalDate.now()}T00:00:00" // day-level cutoff so the cached copy is reusable
        val rows = Http.socrataCached(
            EVENTS, mapOf(
                "\$select" to "event_id,event_name,event_type,event_agency,event_location,street_closure_type,start_date_time,end_date_time",
                "\$where" to "(street_closure_type != 'N/A' OR event_agency = '${MOME.replace("'", "''")}') " +
                    "AND event_borough in (${enabledBoroughs.joinToString(",") { "'${it.displayName}'" }}) " +
                    "AND end_date_time >= '$today'",
                "\$limit" to "5000",
            ),
            maxAgeMinutes = 180,
        )
        return rows.filter { (ts(it, "end_date_time") ?: LocalDateTime.MAX) >= now }.mapNotNull { row ->
            val seg = matchingSegment(row.optString("event_location"), nearby) ?: return@mapNotNull null
            val isFilm = row.optString("event_agency") == MOME
            TempRestriction(
                id = "ev:" + row.optString("event_id"),
                kind = if (isFilm) AlertKind.FILM else AlertKind.EVENT,
                title = listOf(row.optString("event_name"), row.optString("street_closure_type"))
                    .filter { it.isNotBlank() && it != "N/A" }.joinToString(" · "),
                location = pretty(seg),
                start = ts(row, "start_date_time"), end = ts(row, "end_date_time"),
                approximate = true,
            )
        }
    }

    // =====================================================================
    // Film permits
    // Note: as of Dec 2026 the city's Film Permits dataset hasn't been updated since late
    // August 2026, so this usually returns nothing. It resumes automatically if the city does.
    // =====================================================================

    private fun film(nearby: Nearby): List<TempRestriction> {
        val now = LocalDateTime.now()
        val today = "${LocalDate.now()}T00:00:00"
        val rows = Http.socrataCached(
            FILM, mapOf(
                "\$select" to "eventid,category,subcategoryname,parkingheld,startdatetime,enddatetime",
                "\$where" to "borough in (${enabledBoroughs.joinToString(",") { "'${it.displayName}'" }}) AND enddatetime >= '$today'",
                "\$limit" to "2000",
            ),
            maxAgeMinutes = 180,
        )
        return rows.filter { (ts(it, "enddatetime") ?: LocalDateTime.MAX) >= now }.mapNotNull { row ->
            val seg = matchingSegment(row.optString("parkingheld"), nearby) ?: return@mapNotNull null
            TempRestriction(
                id = "fm:" + row.optString("eventid"),
                kind = AlertKind.FILM,
                title = listOf(row.optString("category"), row.optString("subcategoryname"))
                    .filter { it.isNotBlank() }.joinToString(" · ") + " — parking held",
                location = pretty(seg),
                start = ts(row, "startdatetime"), end = ts(row, "enddatetime"),
                approximate = true,
            )
        }
    }

    // =====================================================================

    private fun ts(row: JSONObject, field: String): LocalDateTime? =
        row.optString(field).takeIf { it.isNotBlank() }?.let {
            runCatching { LocalDateTime.parse(it.take(19)) }.getOrNull()
        }

    /** "37 AVENUE" -> "37 Avenue" (keeps things readable). */
    fun pretty(s: String): String =
        s.trim().replace(Regex("""\s+"""), " ").lowercase()
            .split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
            .replace("Dot ", "DOT ")
}
