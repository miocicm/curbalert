package com.curbalert.app.data

import org.json.JSONObject
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.hypot

/**
 * Everything the app knows about one parked spot, pulled from NYC Open Data.
 * Field names below were checked against the live datasets (Dec 2026).
 */
object NycRepository {
    private const val SIGNS = "nfid-uabd"            // Parking Regulation Locations and Signs
    private const val CLOSURES_BLOCK = "i6b5-j7bu"   // Street Closures due to construction, by block
    private const val CLOSURES_INT = "478a-yykk"     // Street Closures due to construction, by intersection
    private const val EVENTS = "tvpp-9vvx"           // NYC Permitted Event Information
    private const val FILM = "tg4x-b46p"             // Film Permits
    private const val MOME = "Mayor's Office of Media & Entertainment"

    /** Street-cleaning signs are looked up within this distance of the car. */
    private const val CLEANING_RADIUS_FT = 250.0

    private var aspRefreshedOn: LocalDate? = null

    fun report(car: CarSpot, radiusFeet: Int): SpotReport {
        val errors = mutableListOf<String>()
        if (aspRefreshedOn != LocalDate.now()) {
            AspCalendar.refresh(); aspRefreshedOn = LocalDate.now()
        }
        val (x, y) = StatePlane.fromLatLon(car.lat, car.lon)
        val boroughs = Borough.entries.filter { it.enabled }

        val cleaning = runCatching { cleaningRules(x, y) }
            .onFailure { errors += "Street cleaning: ${it.message}" }.getOrDefault(emptyList())

        val nearby = runCatching { nearbyStreetNames(x, y, radiusFeet.toDouble()) }
            .onFailure { errors += "Nearby streets: ${it.message}" }.getOrNull()

        val restrictions = mutableListOf<TempRestriction>()
        runCatching { restrictions += closures(car, radiusFeet) }
            .onFailure { errors += "Closures: ${it.message}" }
        if (nearby != null) {
            runCatching { restrictions += events(nearby, boroughs) }
                .onFailure { errors += "Events: ${it.message}" }
            runCatching { restrictions += film(nearby, boroughs) }
                .onFailure { errors += "Film permits: ${it.message}" }
        }

        return SpotReport(
            cleaning = cleaning,
            restrictions = restrictions.distinctBy { it.id }.sortedBy { it.start ?: LocalDateTime.MAX },
            carStreet = cleaning.minByOrNull { it.distanceMeters }?.street?.let(::pretty),
            errors = errors,
        )
    }

    // ---------- Street cleaning ----------

    private fun cleaningRules(x: Double, y: Double): List<CleaningRule> {
        val r = CLEANING_RADIUS_FT
        val rows = Http.socrata(
            SIGNS, mapOf(
                "\$select" to "on_street,from_street,to_street,side_of_street,sign_description,sign_x_coord,sign_y_coord",
                "\$where" to "record_type='Current' AND sign_x_coord between ${(x - r).toInt()} and ${(x + r).toInt()} " +
                    "AND sign_y_coord between ${(y - r).toInt()} and ${(y + r).toInt()} " +
                    "AND upper(sign_description) like '%BROOM%'",
                "\$limit" to "200",
            ),
        )
        return rows.mapNotNull { row ->
            val text = row.optString("sign_description")
            if (!SignParser.isStreetCleaning(text)) return@mapNotNull null
            val sx = row.optString("sign_x_coord").toDoubleOrNull() ?: return@mapNotNull null
            val sy = row.optString("sign_y_coord").toDoubleOrNull() ?: return@mapNotNull null
            val distFt = hypot(sx - x, sy - y)
            if (distFt > r) return@mapNotNull null
            val (start, end) = SignParser.parseTimes(text)
            val from = row.optString("from_street"); val to = row.optString("to_street")
            CleaningRule(
                signText = text.replace(Regex("""\s*\(SUPERSEDES[^)]*\)"""), "").trim(),
                street = pretty(row.optString("on_street")) +
                    if (from.isNotBlank() && to.isNotBlank()) " (${pretty(from)} – ${pretty(to)})" else "",
                side = sideName(row.optString("side_of_street")),
                days = SignParser.parseDays(text),
                start = start, end = end,
                distanceMeters = distFt * 0.3048,
            )
        }
            .sortedBy { it.distanceMeters }
            .distinctBy { Triple(it.street, it.side, it.signText) }
    }

    private fun sideName(s: String) = when (s.trim().uppercase()) {
        "N" -> "north"; "S" -> "south"; "E" -> "east"; "W" -> "west"; else -> null
    }

    // ---------- Streets near the car (used to match text-only locations) ----------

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
            val s = Streets.normalize(street)
            if (s in nearby.onStreets &&
                (Streets.normalize(a) in nearby.allStreets || Streets.normalize(b) in nearby.allStreets)
            ) return seg.trim()
        }
        return null
    }

    // ---------- Construction closures (have real map geometry) ----------

    private fun closures(car: CarSpot, radiusFeet: Int): List<TempRestriction> {
        val meters = (radiusFeet * 0.3048).toInt()
        val today = "${LocalDate.now()}T00:00:00"
        val where = "within_circle(the_geom, ${car.lat}, ${car.lon}, $meters) AND work_end_date >= '$today'"
        val block = Http.socrata(CLOSURES_BLOCK, mapOf("\$where" to where, "\$limit" to "200")).map { row ->
            TempRestriction(
                id = "cb:" + row.optString("uniqueid"),
                kind = AlertKind.CLOSURE,
                title = pretty(row.optString("purpose")),
                location = "${pretty(row.optString("onstreetname"))} between ${pretty(row.optString("fromstreetname"))} and ${pretty(row.optString("tostreetname"))}",
                start = ts(row, "work_start_date"), end = ts(row, "work_end_date"),
                approximate = false,
            )
        }
        val inter = Http.socrata(CLOSURES_INT, mapOf("\$where" to where, "\$limit" to "200")).map { row ->
            TempRestriction(
                id = "ci:" + row.optString("uniqueid"),
                kind = AlertKind.CLOSURE,
                title = pretty(row.optString("purpose")),
                location = "${pretty(row.optString("onstreetname"))} at ${pretty(row.optString("fromstreetname"))}",
                start = ts(row, "work_start_date"), end = ts(row, "work_end_date"),
                approximate = false,
            )
        }
        // The same permit often appears once per block; collapse identical location+dates.
        return (block + inter).distinctBy { Triple(it.location, it.start, it.end) }
    }

    // ---------- Events (block parties, street fairs, long film shoots...) ----------

    private fun events(nearby: Nearby, boroughs: List<Borough>): List<TempRestriction> {
        val now = LocalDateTime.now().withNano(0)
        val rows = Http.socrata(
            EVENTS, mapOf(
                "\$select" to "event_id,event_name,event_type,event_agency,event_location,street_closure_type,start_date_time,end_date_time",
                "\$where" to "(street_closure_type != 'N/A' OR event_agency = '${MOME.replace("'", "''")}') " +
                    "AND event_borough in (${boroughs.joinToString(",") { "'${it.displayName}'" }}) " +
                    "AND end_date_time >= '$now'",
                "\$limit" to "5000",
            ),
        )
        return rows.mapNotNull { row ->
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

    // ---------- Film permits ----------
    // Note: as of Dec 2026 the city's Film Permits dataset hasn't been updated since late
    // August 2026, so this usually returns nothing. It starts working again automatically
    // if the city resumes publishing.

    private fun film(nearby: Nearby, boroughs: List<Borough>): List<TempRestriction> {
        val now = LocalDateTime.now().withNano(0)
        val rows = Http.socrata(
            FILM, mapOf(
                "\$select" to "eventid,category,subcategoryname,parkingheld,startdatetime,enddatetime",
                "\$where" to "borough in (${boroughs.joinToString(",") { "'${it.displayName}'" }}) AND enddatetime >= '$now'",
                "\$limit" to "2000",
            ),
        )
        return rows.mapNotNull { row ->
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

    // ---------- helpers ----------

    private fun ts(row: JSONObject, field: String): LocalDateTime? =
        row.optString(field).takeIf { it.isNotBlank() }?.let {
            runCatching { LocalDateTime.parse(it.take(19)) }.getOrNull()
        }

    /** "37 AVENUE" -> "37 Avenue", "DOT IN-HOUSE PAVING" -> "Dot In-house Paving" (keeps it readable). */
    fun pretty(s: String): String =
        s.trim().replace(Regex("""\s+"""), " ").lowercase()
            .split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
            .replace("Dot ", "DOT ")
}
