package com.peretz.barkanwatch

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

/** The Hebrew name and the poster of a title, from TMDB. */
data class Art(val hebrew: String?, val poster: String?, val overview: String? = null)

/**
 * TMDB (themoviedb.org) gives Hebrew names and poster images. It is optional:
 * without the TMDB_API_KEY secret the app shows the English names and no images.
 * Results are kept on the phone so each title is looked up only once.
 */
class Tmdb(ctx: Context) {
    private val key = BuildConfig.TMDB_API_KEY
    private val prefs = ctx.getSharedPreferences("tmdb", Context.MODE_PRIVATE)
    private val memory = ConcurrentHashMap<String, Art>()

    val enabled get() = key.isNotBlank()

    fun cached(item: Title): Art? = item.tmdb?.let { memory[cacheKey(item.isMovie, it)] }

    // "2" : cache version (Israeli titles with a Hebrew original name, and the Hebrew overview)
    private fun cacheKey(movie: Boolean, id: Int) = (if (movie) "m2_" else "t2_") + id

    suspend fun art(item: Title): Art? {
        val id = item.tmdb ?: return null
        if (!enabled) return null
        val k = cacheKey(item.isMovie, id)
        memory[k]?.let { return it }
        prefs.getString(k, null)?.let { s ->
            val o = JSONObject(s)
            val a = Art(o.optString("h").ifBlank { null }, o.optString("p").ifBlank { null }, o.optString("o").ifBlank { null })
            memory[k] = a
            return a
        }
        val text = withContext(Dispatchers.IO) {
            Net.get("https://api.themoviedb.org/3/${if (item.isMovie) "movie" else "tv"}/$id?language=he-IL&api_key=${Net.enc(key)}")
        } ?: return null
        val o = JSONObject(text)
        val name = o.optString(if (item.isMovie) "title" else "name")
        // Without a Hebrew translation TMDB returns the original name: keep it only if it is Hebrew
        // (an Israeli title's original name is already the Hebrew one)
        val hebrew = name.takeIf { it.isNotBlank() && hasHebrew(it) }
        val overview = o.optString("overview").takeIf { it.isNotBlank() && hasHebrew(it) }
        val poster = o.optString("poster_path").takeIf { it.startsWith("/") }?.let { "https://image.tmdb.org/t/p/w185$it" }
        val a = Art(hebrew, poster, overview)
        memory[k] = a
        prefs.edit().putString(k, JSONObject().put("h", hebrew ?: "").put("p", poster ?: "").put("o", overview ?: "").toString()).apply()
        return a
    }

    /** Where a title can be watched in Israel (TMDB data, which comes from JustWatch). */
    data class Where(val stream: List<String>, val rent: List<String>, val buy: List<String>, val link: String?) {
        val all get() = (stream + rent + buy).distinct()
    }

    suspend fun whereToWatch(item: Title): Where? {
        val id = item.tmdb ?: return null
        if (!enabled) return null
        val text = withContext(Dispatchers.IO) {
            Net.get("https://api.themoviedb.org/3/${if (item.isMovie) "movie" else "tv"}/$id/watch/providers?api_key=${Net.enc(key)}")
        } ?: return null
        val il = JSONObject(text).optJSONObject("results")?.optJSONObject("IL") ?: return Where(emptyList(), emptyList(), emptyList(), null)
        fun names(k: String): List<String> {
            val a = il.optJSONArray(k) ?: return emptyList()
            return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optString("provider_name")?.takeIf { n -> n.isNotBlank() } }
        }
        return Where(
            (names("flatrate") + names("free") + names("ads")).distinct(),
            names("rent"), names("buy"),
            il.optString("link").takeIf { it.startsWith("https://") },
        )
    }

    /** TMDB search in Hebrew: (tmdb id, is movie) pairs, best first. */
    suspend fun search(query: String): List<Pair<Int, Boolean>> {
        if (!enabled) return emptyList()
        val text = withContext(Dispatchers.IO) {
            Net.get("https://api.themoviedb.org/3/search/multi?language=he-IL&include_adult=false&query=${Net.enc(query)}&api_key=${Net.enc(key)}")
        } ?: return emptyList()
        val results = JSONObject(text).optJSONArray("results") ?: JSONArray()
        return (0 until results.length()).mapNotNull { i ->
            val o = results.optJSONObject(i) ?: return@mapNotNull null
            when (o.optString("media_type")) {
                "movie" -> o.optInt("id") to true
                "tv" -> o.optInt("id") to false
                else -> null
            }
        }.take(12)
    }

    /** The streaming services TMDB knows in Israel: (id, name). */
    suspend fun providers(tv: Boolean): List<Pair<Int, String>> {
        if (!enabled) return emptyList()
        val text = withContext(Dispatchers.IO) {
            Net.get("https://api.themoviedb.org/3/watch/providers/${if (tv) "tv" else "movie"}?watch_region=IL&api_key=${Net.enc(key)}")
        } ?: return emptyList()
        val a = JSONObject(text).optJSONArray("results") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .map { it.optInt("provider_id") to it.optString("provider_name") }
            .filter { it.first > 0 && it.second.isNotBlank() }
    }

    /** The most popular titles on any of these services in Israel (TMDB ids, one page of 20). */
    suspend fun onServices(ids: List<Int>, tv: Boolean, page: Int): List<Int> {
        if (!enabled || ids.isEmpty()) return emptyList()
        val text = withContext(Dispatchers.IO) {
            Net.get("https://api.themoviedb.org/3/discover/${if (tv) "tv" else "movie"}?watch_region=IL" +
                "&with_watch_providers=${ids.joinToString("|")}&sort_by=popularity.desc&page=$page&api_key=${Net.enc(key)}")
        } ?: return emptyList()
        val a = JSONObject(text).optJSONArray("results") ?: return emptyList()
        return (0 until a.length()).mapNotNull { a.optJSONObject(it)?.optInt("id")?.takeIf { id -> id > 0 } }
    }

    companion object {
        fun hasHebrew(s: String) = s.any { it in '֐'..'׿' }
    }
}
