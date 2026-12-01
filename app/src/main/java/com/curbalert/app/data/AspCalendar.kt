package com.curbalert.app.data

import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDate

/**
 * Alternate Side Parking holiday suspensions.
 * Built-in list from nyc.gov (Dec 2026 + all of 2027), refreshed at runtime from
 * NYC DOT's official .ics files so future years work without an app update.
 * Emergency (snow) suspensions are NOT included — those are announced ad hoc.
 */
object AspCalendar {
    private val builtIn: Set<LocalDate> = listOf(
        // 2026 (remaining)
        "2026-12-08", "2026-12-25",
        // 2027
        "2027-01-01", "2027-01-06", "2027-01-18", "2027-02-05", "2027-02-06", "2027-02-07",
        "2027-02-10", "2027-02-12", "2027-02-15", "2027-03-09", "2027-03-10", "2027-03-23",
        "2027-03-25", "2027-03-26", "2027-03-28", "2027-04-22", "2027-04-23", "2027-04-28",
        "2027-04-29", "2027-04-30", "2027-05-06", "2027-05-16", "2027-05-17", "2027-05-31",
        "2027-06-11", "2027-06-12", "2027-06-18", "2027-06-19", "2027-07-04", "2027-07-05",
        "2027-08-12", "2027-08-15", "2027-09-06", "2027-10-02", "2027-10-03", "2027-10-11",
        "2027-10-16", "2027-10-17", "2027-10-23", "2027-10-24", "2027-10-28", "2027-11-01",
        "2027-11-02", "2027-11-11", "2027-11-25", "2027-12-08", "2027-12-24", "2027-12-25",
        "2027-12-31",
    ).map(LocalDate::parse).toSet()

    @Volatile private var fetched: Set<LocalDate> = emptySet()
    @Volatile private var fetchedYears: Set<Int> = emptySet()

    fun isSuspended(d: LocalDate): Boolean = d in builtIn || d in fetched

    /** Best-effort download of this year's and next year's official calendars. Call off the main thread. */
    fun refresh() {
        val year = LocalDate.now().year
        val out = fetched.toMutableSet()
        val years = fetchedYears.toMutableSet()
        for (y in listOf(year, year + 1)) {
            if (y in years) continue
            try {
                val c = URL("https://www.nyc.gov/html/dot/downloads/misc/$y-alternate-side.ics")
                    .openConnection() as HttpURLConnection
                c.connectTimeout = 10_000; c.readTimeout = 15_000
                if (c.responseCode == 200) {
                    val text = c.inputStream.bufferedReader().use { it.readText() }
                    Regex("""DTSTART[^:\r\n]*:(\d{4})(\d{2})(\d{2})""").findAll(text).forEach {
                        val (yy, mm, dd) = it.destructured
                        out += LocalDate.of(yy.toInt(), mm.toInt(), dd.toInt())
                    }
                    years += y
                }
                c.disconnect()
            } catch (_: Exception) { /* keep built-in list */ }
        }
        fetched = out
        fetchedYears = years
    }
}
