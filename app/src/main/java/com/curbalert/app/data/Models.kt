package com.curbalert.app.data

import java.time.DayOfWeek
import java.time.LocalDateTime
import java.time.LocalTime

/** Boroughs the app knows about. Only enabled ones are queried; flip the flag to expand. */
enum class Borough(val displayName: String, val enabled: Boolean) {
    QUEENS("Queens", true),
    MANHATTAN("Manhattan", false),
    BROOKLYN("Brooklyn", false),
    BRONX("Bronx", false),
    STATEN_ISLAND("Staten Island", false);

    companion object {
        fun fromName(name: String?): Borough? =
            entries.firstOrNull { it.displayName.equals(name?.trim(), ignoreCase = true) }
    }
}

data class CarSpot(val lat: Double, val lon: Double, val savedAtMillis: Long)

/** One street-cleaning (broom) sign near the car, with its parsed schedule. */
data class CleaningRule(
    val signText: String,
    val street: String,
    val side: String?,
    val days: Set<DayOfWeek>,
    val start: LocalTime?,
    val end: LocalTime?,
    val distanceMeters: Double,
)

enum class AlertKind(val label: String) {
    CLOSURE("Street closure"),
    FILM("Film shoot"),
    EVENT("Permitted event"),
}

/** A temporary restriction (closure, film permit, event) that could affect the car. */
data class TempRestriction(
    val id: String,
    val kind: AlertKind,
    val title: String,
    val location: String,
    val start: LocalDateTime?,
    val end: LocalDateTime?,
    /** True when we matched by street name only (no exact map position). */
    val approximate: Boolean,
)

data class LatLon(val lat: Double, val lon: Double)

/** Street-cleaning rules for one side (curb) of a block. */
data class SideRules(
    val side: String,              // "N", "S", "E", "W"
    val rules: List<CleaningRule>,
    val signPoints: List<LatLon>,  // where the broom signs physically stand (along that curb)
)

/** Everything about one block: tapped on the map or where the car is parked. */
data class BlockInfo(
    val street: String,            // "83 Street"
    val fromStreet: String,        // "37 Avenue"
    val toStreet: String,          // "35 Avenue"
    val sides: List<SideRules>,    // empty = no street cleaning on this block
    val restrictions: List<TempRestriction>,
    val closureLines: List<List<LatLon>>, // red lines/dots to draw for closures
    val runsNorthSouth: Boolean,   // for the diagram orientation
    val fromEnd: LatLon?,          // approximate ends of the block for the diagram labels
    val toEnd: LatLon?,
)

data class SpotReport(
    val block: BlockInfo?,
    val cleaning: List<CleaningRule>,
    val restrictions: List<TempRestriction>,
    val carStreet: String?,
    val errors: List<String>,
)
