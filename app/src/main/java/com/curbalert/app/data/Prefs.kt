package com.curbalert.app.data

import android.content.Context

/** Small key-value store for the car spot, settings and which alerts were already sent. */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("curbalert", Context.MODE_PRIVATE)

    var car: CarSpot?
        get() {
            if (!sp.contains("car_lat")) return null
            return CarSpot(
                java.lang.Double.longBitsToDouble(sp.getLong("car_lat", 0)),
                java.lang.Double.longBitsToDouble(sp.getLong("car_lon", 0)),
                sp.getLong("car_time", 0),
            )
        }
        set(v) {
            val e = sp.edit()
            if (v == null) {
                e.remove("car_lat").remove("car_lon").remove("car_time")
            } else {
                e.putLong("car_lat", java.lang.Double.doubleToRawLongBits(v.lat))
                    .putLong("car_lon", java.lang.Double.doubleToRawLongBits(v.lon))
                    .putLong("car_time", v.savedAtMillis)
            }
            // New spot: forget alerts sent for the old one.
            e.remove("seen_ids").remove("cleaning_notified_for")
            e.apply()
        }

    /** Radius (feet) around the car for closure / permit alerts. */
    var radiusFeet: Int
        get() = sp.getInt("radius_ft", 500)
        set(v) = sp.edit().putInt("radius_ft", v).apply()

    var seenIds: Set<String>
        get() = sp.getStringSet("seen_ids", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("seen_ids", v).apply()

    /** ISO date of the cleaning day we already sent a "move your car" alert for. */
    var cleaningNotifiedFor: String?
        get() = sp.getString("cleaning_notified_for", null)
        set(v) = sp.edit().putString("cleaning_notified_for", v).apply()

    /** Bluetooth MAC address of the car (auto-park when the phone disconnects from it). */
    var carBtAddress: String?
        get() = sp.getString("car_bt_addr", null)
        set(v) = sp.edit().putString("car_bt_addr", v).apply()

    var carBtName: String?
        get() = sp.getString("car_bt_name", null)
        set(v) = sp.edit().putString("car_bt_name", v).apply()

    /** Auto-park when Android detects driving -> stopped/walking. */
    var driveDetect: Boolean
        get() = sp.getBoolean("drive_detect", false)
        set(v) = sp.edit().putBoolean("drive_detect", v).apply()

    // ---- Auto-detect confirmation state ----
    /** A spot captured at a disconnect / stop, waiting to be confirmed (lat, lon, accuracy m, time, source). */
    fun setCandidate(lat: Double, lon: Double, acc: Float, time: Long, source: String) = sp.edit()
        .putLong("cand_lat", java.lang.Double.doubleToRawLongBits(lat))
        .putLong("cand_lon", java.lang.Double.doubleToRawLongBits(lon))
        .putFloat("cand_acc", acc).putLong("cand_time", time).putString("cand_src", source).apply()

    data class Candidate(val lat: Double, val lon: Double, val acc: Float, val time: Long, val source: String)

    val candidate: Candidate?
        get() = if (!sp.contains("cand_time")) null else Candidate(
            java.lang.Double.longBitsToDouble(sp.getLong("cand_lat", 0)),
            java.lang.Double.longBitsToDouble(sp.getLong("cand_lon", 0)),
            sp.getFloat("cand_acc", 0f), sp.getLong("cand_time", 0), sp.getString("cand_src", "auto") ?: "auto",
        )

    fun clearCandidate() = sp.edit().remove("cand_lat").remove("cand_lon").remove("cand_acc").remove("cand_time").remove("cand_src").apply()

    /** Last time the phone (re)connected to the car's Bluetooth. */
    var lastCarConnectMillis: Long
        get() = sp.getLong("last_car_connect", 0)
        set(v) = sp.edit().putLong("last_car_connect", v).apply()

    /** Last time Android reported driving started. */
    var lastDriveStartMillis: Long
        get() = sp.getLong("last_drive_start", 0)
        set(v) = sp.edit().putLong("last_drive_start", v).apply()

    var lastCheckMillis: Long
        get() = sp.getLong("last_check", 0)
        set(v) = sp.edit().putLong("last_check", v).apply()

    var lastCheckError: String?
        get() = sp.getString("last_check_error", null)
        set(v) = sp.edit().putString("last_check_error", v).apply()
}
