package com.curbalert.app.data

data class SearchResult(val label: String, val lat: Double, val lon: Double)

/**
 * Address / place search.
 *  - NYC GeoSearch (NYC Planning, free, no key): best for NYC addresses like "37-12 82 St".
 *  - OpenStreetMap Nominatim fallback for places outside NYC (only on submit, per its usage policy).
 */
object Geocoder {

    /** Typeahead suggestions while typing (NYC only). */
    fun autocomplete(text: String): List<SearchResult> {
        if (text.trim().length < 3) return emptyList()
        val j = Http.json("https://geosearch.planninglabs.nyc/v2/autocomplete?text=${Http.enc(text.trim())}")
        return parseGeoJson(j)
    }

    /** Full search when the user presses Enter: NYC first, then the rest of the world. */
    fun search(text: String): List<SearchResult> {
        val q = text.trim()
        if (q.isEmpty()) return emptyList()
        val nyc = runCatching {
            parseGeoJson(Http.json("https://geosearch.planninglabs.nyc/v2/search?text=${Http.enc(q)}&size=8"))
        }.getOrDefault(emptyList())
        if (nyc.isNotEmpty()) return nyc
        val arr = org.json.JSONArray(
            Http.text("https://nominatim.openstreetmap.org/search?format=jsonv2&limit=8&countrycodes=us&q=${Http.enc(q)}"),
        )
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            SearchResult(o.optString("display_name"), o.getString("lat").toDouble(), o.getString("lon").toDouble())
        }
    }

    private fun parseGeoJson(j: org.json.JSONObject): List<SearchResult> {
        val feats = j.optJSONArray("features") ?: return emptyList()
        return List(feats.length()) { i ->
            val f = feats.getJSONObject(i)
            val c = f.getJSONObject("geometry").getJSONArray("coordinates")
            val label = f.getJSONObject("properties").optString("label")
                .removeSuffix(", USA").removeSuffix(", NY")
            SearchResult(label, c.getDouble(1), c.getDouble(0))
        }
    }
}
