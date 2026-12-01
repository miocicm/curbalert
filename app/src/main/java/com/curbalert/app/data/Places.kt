package com.curbalert.app.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A saved point of interest ("Home", "Mom & Dad's", "Gym"...). */
data class Place(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val iconKey: String,
    val lat: Double,
    val lon: Double,
)

/** Game-style map markers: an emoji on a colored badge. */
data class PlaceIcon(val key: String, val emoji: String, val color: Int, val label: String)

object PlaceIcons {
    val all: List<PlaceIcon> = listOf(
        PlaceIcon("home", "🏠", 0xFF2E7D32.toInt(), "Home"),
        PlaceIcon("family", "👪", 0xFFAD1457.toInt(), "Family"),
        PlaceIcon("heart", "❤️", 0xFFC62828.toInt(), "Favorite"),
        PlaceIcon("work", "💼", 0xFF4E342E.toInt(), "Work"),
        PlaceIcon("school", "🎓", 0xFF283593.toInt(), "School"),
        PlaceIcon("food", "🍔", 0xFFEF6C00.toInt(), "Food"),
        PlaceIcon("coffee", "☕", 0xFF6D4C41.toInt(), "Coffee"),
        PlaceIcon("shop", "🛒", 0xFF00838F.toInt(), "Shopping"),
        PlaceIcon("gym", "🏋️", 0xFF37474F.toInt(), "Gym"),
        PlaceIcon("health", "🏥", 0xFFD32F2F.toInt(), "Medical"),
        PlaceIcon("worship", "⛪", 0xFF5E35B1.toInt(), "Worship"),
        PlaceIcon("park", "🌳", 0xFF388E3C.toInt(), "Park"),
        PlaceIcon("parking", "🅿️", 0xFF1565C0.toInt(), "Parking"),
        PlaceIcon("gas", "⛽", 0xFF455A64.toInt(), "Gas"),
        PlaceIcon("game", "🎮", 0xFF6A1B9A.toInt(), "Fun"),
        PlaceIcon("friend", "🧑‍🤝‍🧑", 0xFF00897B.toInt(), "Friends"),
        PlaceIcon("star", "⭐", 0xFFF9A825.toInt(), "Star"),
        PlaceIcon("flag", "🚩", 0xFFB71C1C.toInt(), "Flag"),
        PlaceIcon("pin", "📍", 0xFF424242.toInt(), "Pin"),
        PlaceIcon("treasure", "💎", 0xFF0277BD.toInt(), "Treasure"),
    )

    fun byKey(key: String): PlaceIcon = all.firstOrNull { it.key == key } ?: all.last { it.key == "pin" }
}

class PlaceStore(context: Context) {
    private val sp = context.getSharedPreferences("curbalert_places", Context.MODE_PRIVATE)

    fun load(): List<Place> {
        val raw = sp.getString("places", null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                Place(o.getString("id"), o.getString("name"), o.getString("icon"), o.getDouble("lat"), o.getDouble("lon"))
            }
        }.getOrDefault(emptyList())
    }

    fun save(places: List<Place>) {
        val arr = JSONArray()
        places.forEach {
            arr.put(JSONObject().put("id", it.id).put("name", it.name).put("icon", it.iconKey).put("lat", it.lat).put("lon", it.lon))
        }
        sp.edit().putString("places", arr.toString()).apply()
    }
}
