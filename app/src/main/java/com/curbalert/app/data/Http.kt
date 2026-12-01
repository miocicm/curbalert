package com.curbalert.app.data

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object Http {
    private fun get(url: String): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.setRequestProperty("Accept", "application/json")
        c.setRequestProperty("User-Agent", "CurbAlert/0.1 (personal Android app)")
        if (url.contains("data.cityofnewyork.us") && com.curbalert.app.BuildConfig.SOCRATA_APP_TOKEN.isNotEmpty()) {
            c.setRequestProperty("X-App-Token", com.curbalert.app.BuildConfig.SOCRATA_APP_TOKEN)
        }
        try {
            val code = c.responseCode
            val body = (if (code in 200..299) c.inputStream else c.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw RuntimeException("HTTP $code: ${body.take(200)}")
            return body
        } finally {
            c.disconnect()
        }
    }

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    /** Socrata (NYC Open Data) query: returns rows as JSON objects. */
    fun socrata(datasetId: String, params: Map<String, String>): List<JSONObject> {
        val q = params.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }
        val arr = JSONArray(get("https://data.cityofnewyork.us/resource/$datasetId.json?$q"))
        return List(arr.length()) { arr.getJSONObject(it) }
    }

    /** Folder for cached responses (set by the Application at startup). */
    @Volatile var cacheDir: java.io.File? = null

    /**
     * Same as [socrata] but reuses a saved copy for [maxAgeMinutes]. Used for borough-wide lists
     * (events, film permits) that every check would otherwise re-download.
     */
    fun socrataCached(datasetId: String, params: Map<String, String>, maxAgeMinutes: Long): List<JSONObject> {
        val dir = cacheDir ?: return socrata(datasetId, params)
        val q = params.entries.joinToString("&") { "${enc(it.key)}=${enc(it.value)}" }
        val f = java.io.File(dir, "soda_" + Integer.toHexString((datasetId + q).hashCode()) + ".json")
        val fresh = f.exists() && System.currentTimeMillis() - f.lastModified() < maxAgeMinutes * 60_000
        val text = if (fresh) f.readText() else {
            get("https://data.cityofnewyork.us/resource/$datasetId.json?$q").also { runCatching { f.writeText(it) } }
        }
        val arr = JSONArray(text)
        return List(arr.length()) { arr.getJSONObject(it) }
    }

    fun json(url: String): JSONObject = JSONObject(get(url))

    fun text(url: String): String = get(url)
}
