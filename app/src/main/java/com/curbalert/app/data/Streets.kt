package com.curbalert.app.data

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

object Streets {
    private val suffixes = mapOf(
        "AVE" to "AVENUE", "AV" to "AVENUE", "ST" to "STREET", "RD" to "ROAD",
        "DR" to "DRIVE", "PL" to "PLACE", "BLVD" to "BOULEVARD", "PKWY" to "PARKWAY",
        "LN" to "LANE", "TER" to "TERRACE", "CT" to "COURT", "HWY" to "HIGHWAY",
        "EXPY" to "EXPRESSWAY", "TPKE" to "TURNPIKE",
        "N" to "NORTH", "S" to "SOUTH", "E" to "EAST", "W" to "WEST",
    )

    /** "37th Ave" / "37 AVENUE" / "37 Av." -> "37 AVENUE" so names from different sources compare. */
    fun normalize(name: String): String =
        name.uppercase()
            .replace(Regex("""[.,]"""), " ")
            .replace(Regex("""\b(\d+)(ST|ND|RD|TH)\b"""), "$1")
            .split(Regex("""\s+""")).filter { it.isNotBlank() }
            .joinToString(" ") { suffixes[it] ?: it }

    fun metersBetween(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * r * atan2(sqrt(a), sqrt(1 - a))
    }
}
