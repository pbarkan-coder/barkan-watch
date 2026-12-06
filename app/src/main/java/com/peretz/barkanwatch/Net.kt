package com.peretz.barkanwatch

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/** Small HTTPS GET helper for TMDB. */
object Net {
    fun get(url: String, maxChars: Int = 2_000_000): String? {
        val conn = URL(url).openConnection() as? HttpsURLConnection ?: return null
        return try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("User-Agent", "BarkanWatch/${BuildConfig.VERSION_NAME}")
            conn.setRequestProperty("Accept", "application/json")
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            conn.inputStream.bufferedReader().use { it.readText().take(maxChars) }
        } catch (e: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
}
