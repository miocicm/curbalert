package com.curbalert.app.data

data class SearchResult(val label: String, val lat: Double, val lon: Double)

/**
 * Address / place search with NYC GeoSearch (NYC Planning, free, no key).
 * Covers the five boroughs, which is this app's scope.
 */
object Geocoder {

    /** Typeahead suggestions while typing. */
    fun autocomplete(text: String): List<SearchResult> {
        if (text.trim().length < 3) return emptyList()
        return parseGeoJson(Http.json("https://geosearch.planninglabs.nyc/v2/autocomplete?text=${Http.enc(text.trim())}"))
    }

    /** Full search when the user presses Enter. */
    fun search(text: String): List<SearchResult> {
        val q = text.trim()
        if (q.isEmpty()) return emptyList()
        return parseGeoJson(Http.json("https://geosearch.planninglabs.nyc/v2/search?text=${Http.enc(q)}&size=8"))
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
