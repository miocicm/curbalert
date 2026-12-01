package com.curbalert.app.data

import java.time.DayOfWeek
import java.time.LocalTime

/**
 * Parses NYC DOT broom-sign text such as
 *   "NO PARKING (SANITATION BROOM SYMBOL) 8:30AM-10AM TUES & FRI <->"
 *   "NO PARKING (SANITATION BROOM SYMBOL) MONDAY THURSDAY 11:30AM-1PM"
 *   "NO PARKING (SANITATION BROOM SYMBOL) 7AM-7:30AM EXCEPT SUNDAY"
 * into days + a time window. Anything it can't read is left null and the raw
 * sign text is still shown to the user.
 */
object SignParser {

    fun isStreetCleaning(text: String): Boolean {
        val t = text.uppercase()
        return "BROOM" in t || "SANITATION" in t
    }

    private val timeRange = Regex(
        """(\d{1,2})(?::(\d{2}))?\s*(AM|PM|A|P)?\s*(?:-|TO)\s*(\d{1,2})(?::(\d{2}))?\s*(AM|PM|A|P)""",
    )

    private val dayTokens: List<Pair<Regex, DayOfWeek>> = listOf(
        Regex("""\bMON(DAY)?\b""") to DayOfWeek.MONDAY,
        Regex("""\bTUE(S|SDAY)?\b""") to DayOfWeek.TUESDAY,
        Regex("""\bWED(NESDAY)?\b""") to DayOfWeek.WEDNESDAY,
        Regex("""\bTHU(R|RS|RSDAY)?\b""") to DayOfWeek.THURSDAY,
        Regex("""\bFRI(DAY)?\b""") to DayOfWeek.FRIDAY,
        Regex("""\bSAT(URDAY)?\b""") to DayOfWeek.SATURDAY,
        Regex("""\bSUN(DAY)?\b""") to DayOfWeek.SUNDAY,
    )

    fun parseTimes(text: String): Pair<LocalTime?, LocalTime?> {
        val m = timeRange.find(text.uppercase()) ?: return null to null
        val (h1, m1, ap1Raw, h2, m2, ap2) = m.destructured
        val endMer = ap2.take(1)
        val startMer = if (ap1Raw.isNotEmpty()) ap1Raw.take(1) else {
            // "8-9:30AM" -> both AM; "11-1PM" -> 11AM-1PM
            val sh = h1.toInt(); val eh = h2.toInt()
            if (endMer == "P" && sh != 12 && sh > eh) "A" else endMer
        }
        return to24(h1.toInt(), m1, startMer) to to24(h2.toInt(), m2, endMer)
    }

    private fun to24(h: Int, m: String, mer: String): LocalTime? {
        if (h !in 1..12) return null
        var hour = h % 12
        if (mer == "P") hour += 12
        return LocalTime.of(hour, m.ifEmpty { "0" }.toInt())
    }

    fun parseDays(text: String): Set<DayOfWeek> {
        val t = text.uppercase()
        val all = DayOfWeek.entries.toSet()
        if ("EXCEPT" in t) {
            val after = t.substringAfter("EXCEPT")
            val excluded = dayTokens.filter { it.first.containsMatchIn(after) }.map { it.second }
            return all - excluded.toSet()
        }
        // "MON THRU FRI" style ranges
        val thru = Regex("""\b(MON|TUE|WED|THU|FRI|SAT|SUN)\w*\s+(?:THRU|THROUGH|-)\s+(MON|TUE|WED|THU|FRI|SAT|SUN)\w*""")
            .find(t)
        if (thru != null) {
            val a = dayFromPrefix(thru.groupValues[1]); val b = dayFromPrefix(thru.groupValues[2])
            if (a != null && b != null) {
                val out = mutableSetOf<DayOfWeek>()
                var d: DayOfWeek = a
                while (true) { out += d; if (d == b) break; d = d.plus(1) }
                return out
            }
        }
        val found = dayTokens.filter { it.first.containsMatchIn(t) }.map { it.second }.toSet()
        return if (found.isEmpty() && ("ANYTIME" in t || "DAILY" in t)) all else found
    }

    private fun dayFromPrefix(p: String): DayOfWeek? = when (p.take(3)) {
        "MON" -> DayOfWeek.MONDAY; "TUE" -> DayOfWeek.TUESDAY; "WED" -> DayOfWeek.WEDNESDAY
        "THU" -> DayOfWeek.THURSDAY; "FRI" -> DayOfWeek.FRIDAY; "SAT" -> DayOfWeek.SATURDAY
        "SUN" -> DayOfWeek.SUNDAY; else -> null
    }
}
