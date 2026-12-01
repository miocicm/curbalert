package com.curbalert.app.data

import kotlin.math.*

/**
 * Lat/lon -> NY State Plane Long Island (EPSG:2263, US survey feet), the coordinate
 * system NYC DOT uses for sign_x_coord / sign_y_coord. Lambert Conformal Conic, GRS80.
 * Checked against live data: 37 Ave & 82 St, Jackson Heights lands on that block's signs.
 */
object StatePlane {
    private const val A = 6378137.0
    private const val F = 1 / 298.257222101
    private val E = sqrt(2 * F - F * F)
    private val P1 = Math.toRadians(41 + 2 / 60.0)
    private val P2 = Math.toRadians(40 + 40 / 60.0)
    private val P0 = Math.toRadians(40 + 10 / 60.0)
    private val L0 = Math.toRadians(-74.0)
    private const val FT = 1200.0 / 3937.0
    private const val FALSE_EASTING_FT = 984250.0

    private fun m(p: Double) = cos(p) / sqrt(1 - E * E * sin(p).pow(2))
    private fun t(p: Double) = tan(PI / 4 - p / 2) / ((1 - E * sin(p)) / (1 + E * sin(p))).pow(E / 2)

    private val N = (ln(m(P1)) - ln(m(P2))) / (ln(t(P1)) - ln(t(P2)))
    private val BIG_F = m(P1) / (N * t(P1).pow(N))
    private val R0 = A * BIG_F * t(P0).pow(N)

    /** Inverse: (x, y) feet -> (lat, lon). */
    fun toLatLon(xFt: Double, yFt: Double): Pair<Double, Double> {
        val xm = (xFt - FALSE_EASTING_FT) * FT
        val ym = R0 - yFt * FT
        val r = sign(N) * sqrt(xm * xm + ym * ym)
        val t = (r / (A * BIG_F)).pow(1 / N)
        val theta = atan2(xm, ym)
        val lon = theta / N + L0
        var phi = PI / 2 - 2 * atan(t)
        repeat(6) {
            phi = PI / 2 - 2 * atan(t * ((1 - E * sin(phi)) / (1 + E * sin(phi))).pow(E / 2))
        }
        return Math.toDegrees(phi) to Math.toDegrees(lon)
    }

    /** Returns (x, y) in feet. */
    fun fromLatLon(lat: Double, lon: Double): Pair<Double, Double> {
        val r = A * BIG_F * t(Math.toRadians(lat)).pow(N)
        val th = N * (Math.toRadians(lon) - L0)
        return (r * sin(th)) / FT + FALSE_EASTING_FT to (R0 - r * cos(th)) / FT
    }
}
