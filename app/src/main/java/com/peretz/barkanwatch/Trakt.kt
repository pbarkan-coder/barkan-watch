package com.peretz.barkanwatch

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.LocalDate
import javax.net.ssl.HttpsURLConnection

/** A movie or a show as Trakt describes it. */
data class Title(
    val type: String,            // "movie" or "show"
    val trakt: Int,
    val tmdb: Int?,
    val slug: String,
    val title: String,
    val year: Int?,
    val genres: List<String> = emptyList(),
    val overview: String = "",
) {
    val isMovie get() = type == "movie"
    val key get() = "$type:$trakt"
    val traktUrl get() = "https://trakt.tv/${if (isMovie) "movies" else "shows"}/$slug"
}

data class Episode(val trakt: Int, val season: Int, val number: Int, val title: String) {
    val code get() = "עונה $season, פרק $number"
}

data class UpNext(val show: Title, val next: Episode, val aired: Int, val completed: Int, val lastWatched: Instant?)
data class CalendarEntry(val show: Title, val episode: Episode, val airs: Instant)
data class Watched(val item: Title, val lastWatched: Instant?, val plays: Int, val rating: Int?)
data class Listed(val item: Title, val listedAt: Instant?)
data class DeviceCode(val deviceCode: String, val userCode: String, val url: String, val expiresIn: Int, val interval: Int)

class TraktException(message: String) : Exception(message)

/**
 * The Trakt API (https://trakt.docs.apiary.io). Signing in uses the device flow:
 * the app shows a short code, the user approves it on trakt.tv, and the app
 * receives tokens. The password never passes through the app.
 */
class Trakt(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("trakt", Context.MODE_PRIVATE)
    private val clientId = BuildConfig.TRAKT_CLIENT_ID
    private val clientSecret = BuildConfig.TRAKT_CLIENT_SECRET

    val configured get() = clientId.isNotBlank() && clientSecret.isNotBlank()
    val loggedIn get() = !prefs.getString("access", null).isNullOrBlank()
    val userName get() = prefs.getString("user", "") ?: ""

    fun logout() = prefs.edit().clear().apply()

    // ---------------------------------------------------------------- HTTP

    private data class Reply(val code: Int, val body: String)

    private fun call(method: String, path: String, body: JSONObject? = null, auth: Boolean = true): Reply {
        val conn = URL(API + path).openConnection() as? HttpsURLConnection ?: throw TraktException("HTTPS only")
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("User-Agent", "BarkanWatch/${BuildConfig.VERSION_NAME}")
            conn.setRequestProperty("trakt-api-version", "2")
            conn.setRequestProperty("trakt-api-key", clientId)
            if (auth) prefs.getString("access", null)?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
            if (body != null) {
                conn.doOutput = true
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader()?.use { it.readText().take(20_000_000) } ?: ""
            return Reply(code, text)
        } finally {
            conn.disconnect()
        }
    }

    /** A signed-in call; refreshes the token once when Trakt says it expired. */
    private fun request(method: String, path: String, body: JSONObject? = null): String {
        if (System.currentTimeMillis() / 1000 > prefs.getLong("expires", Long.MAX_VALUE) - 3600) refresh()
        var r = call(method, path, body)
        if (r.code == 401 && refresh()) r = call(method, path, body)
        return when {
            r.code in 200..299 -> r.body
            r.code == 401 -> { logout(); throw TraktException("החיבור ל-Trakt פג. התחבר מחדש.") }
            r.code == 429 -> throw TraktException("Trakt מבקש להאט. נסה שוב בעוד דקה.")
            r.code >= 500 -> throw TraktException("השרת של Trakt לא זמין כרגע (${r.code}).")
            else -> throw TraktException("Trakt החזיר שגיאה ${r.code}.")
        }
    }

    private suspend fun get(path: String): String = withContext(Dispatchers.IO) { request("GET", path) }
    private suspend fun post(path: String, body: JSONObject): String = withContext(Dispatchers.IO) { request("POST", path, body) }

    private fun saveTokens(json: String) {
        val o = JSONObject(json)
        prefs.edit()
            .putString("access", o.getString("access_token"))
            .putString("refresh", o.optString("refresh_token"))
            .putLong("expires", o.optLong("created_at") + o.optLong("expires_in", 7_776_000))
            .apply()
    }

    private fun refresh(): Boolean {
        val token = prefs.getString("refresh", null) ?: return false
        val body = JSONObject()
            .put("refresh_token", token)
            .put("client_id", clientId)
            .put("client_secret", clientSecret)
            .put("redirect_uri", "urn:ietf:wg:oauth:2.0:oob")
            .put("grant_type", "refresh_token")
        val r = call("POST", "/oauth/token", body, auth = false)
        if (r.code != 200) return false
        saveTokens(r.body)
        return true
    }

    // ---------------------------------------------------------------- Sign in

    suspend fun deviceCode(): DeviceCode = withContext(Dispatchers.IO) {
        val r = call("POST", "/oauth/device/code", JSONObject().put("client_id", clientId), auth = false)
        if (r.code != 200) throw TraktException("לא התקבל קוד מ-Trakt (${r.code}). בדוק את ה-Client ID.")
        val o = JSONObject(r.body)
        DeviceCode(
            o.getString("device_code"), o.getString("user_code"),
            o.optString("verification_url", "https://trakt.tv/activate"),
            o.optInt("expires_in", 600), o.optInt("interval", 5),
        )
    }

    /** One poll: true when signed in, false while waiting; throws when the code is no longer usable. */
    suspend fun pollToken(code: DeviceCode): Boolean = withContext(Dispatchers.IO) {
        val body = JSONObject().put("code", code.deviceCode).put("client_id", clientId).put("client_secret", clientSecret)
        val r = call("POST", "/oauth/device/token", body, auth = false)
        when (r.code) {
            200 -> {
                saveTokens(r.body)
                runCatching {
                    val me = JSONObject(request("GET", "/users/settings")).optJSONObject("user")
                    val name = me?.optString("name")?.takeIf { it.isNotBlank() } ?: me?.optString("username") ?: ""
                    prefs.edit().putString("user", name).apply()
                }
                true
            }
            400, 429 -> false
            404 -> throw TraktException("הקוד לא תקין.")
            409 -> throw TraktException("הקוד כבר אושר.")
            410 -> throw TraktException("תוקף הקוד פג. נסה שוב.")
            418 -> throw TraktException("הגישה נדחתה ב-Trakt.")
            else -> throw TraktException("שגיאה ${r.code} בהתחברות. בדוק את ה-Client Secret.")
        }
    }

    // ---------------------------------------------------------------- Parsing

    private fun title(type: String, o: JSONObject?): Title? {
        o ?: return null
        val ids = o.optJSONObject("ids") ?: return null
        val trakt = ids.optInt("trakt").takeIf { it > 0 } ?: return null
        val genres = o.optJSONArray("genres")?.let { a -> List(a.length()) { a.optString(it) } } ?: emptyList()
        return Title(
            type, trakt,
            ids.optInt("tmdb").takeIf { it > 0 },
            ids.optString("slug").ifBlank { trakt.toString() },
            o.optString("title").ifBlank { "?" },
            o.optInt("year").takeIf { it > 0 },
            genres,
            o.optString("overview").takeIf { it != "null" } ?: "",
        )
    }

    private fun episode(o: JSONObject?): Episode? {
        o ?: return null
        val id = o.optJSONObject("ids")?.optInt("trakt")?.takeIf { it > 0 } ?: return null
        val name = o.optString("title").takeIf { it.isNotBlank() && it != "null" } ?: ""
        return Episode(id, o.optInt("season"), o.optInt("number"), name)
    }

    private fun instant(s: String?): Instant? = s?.takeIf { it.isNotBlank() && it != "null" }?.let { runCatching { Instant.parse(it) }.getOrNull() }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

    // ---------------------------------------------------------------- Up next

    /** The next unwatched episode of each show watched recently, newest first. */
    suspend fun upNext(limit: Int = 40): List<UpNext> = coroutineScope {
        val shows = JSONArray(get("/sync/watched/shows?extended=noseasons")).objects()
            .mapNotNull { o -> title("show", o.optJSONObject("show"))?.let { it to instant(o.optString("last_watched_at")) } }
            .sortedByDescending { it.second ?: Instant.EPOCH }
            .take(limit)
        val gate = Semaphore(6)
        shows.map { (show, last) ->
            async {
                gate.withPermit {
                    runCatching { progress(show, last) }.getOrNull()
                }
            }
        }.awaitAll().filterNotNull()
    }

    suspend fun progress(show: Title, last: Instant?): UpNext? {
        val o = JSONObject(get("/shows/${show.trakt}/progress/watched?hidden=false&specials=false&count_specials=false"))
        val next = episode(o.optJSONObject("next_episode")) ?: return null
        return UpNext(show, next, o.optInt("aired"), o.optInt("completed"), last)
    }

    // ---------------------------------------------------------------- Calendar

    /** Episodes of the followed shows from [from], for [days] days. */
    suspend fun calendar(from: LocalDate, days: Int): List<CalendarEntry> =
        JSONArray(get("/calendars/my/shows/$from/$days")).objects().mapNotNull { o ->
            val show = title("show", o.optJSONObject("show")) ?: return@mapNotNull null
            val ep = episode(o.optJSONObject("episode")) ?: return@mapNotNull null
            val airs = instant(o.optString("first_aired")) ?: return@mapNotNull null
            CalendarEntry(show, ep, airs)
        }.sortedBy { it.airs }

    // ---------------------------------------------------------------- History

    private suspend fun ratings(kind: String): Map<Int, Int> =
        JSONArray(get("/sync/ratings/$kind")).objects().mapNotNull { o ->
            val t = o.optJSONObject(if (kind == "movies") "movie" else "show")
            val id = t?.optJSONObject("ids")?.optInt("trakt") ?: return@mapNotNull null
            id to o.optInt("rating")
        }.toMap()

    /** Everything watched: movies and shows, with the user's rating when there is one. */
    suspend fun watched(): List<Watched> = coroutineScope {
        val movies = async { get("/sync/watched/movies?extended=full") }
        val shows = async { get("/sync/watched/shows?extended=full,noseasons") }
        val movieRatings = async { runCatching { ratings("movies") }.getOrDefault(emptyMap()) }
        val showRatings = async { runCatching { ratings("shows") }.getOrDefault(emptyMap()) }
        val mr = movieRatings.await()
        val sr = showRatings.await()
        val list = JSONArray(movies.await()).objects().mapNotNull { o ->
            title("movie", o.optJSONObject("movie"))?.let { Watched(it, instant(o.optString("last_watched_at")), o.optInt("plays"), mr[it.trakt]) }
        } + JSONArray(shows.await()).objects().mapNotNull { o ->
            title("show", o.optJSONObject("show"))?.let { Watched(it, instant(o.optString("last_watched_at")), o.optInt("plays"), sr[it.trakt]) }
        }
        list.sortedByDescending { it.lastWatched ?: Instant.EPOCH }
    }

    // ---------------------------------------------------------------- Watchlist

    suspend fun watchlist(): List<Listed> =
        JSONArray(get("/sync/watchlist?extended=full")).objects().mapNotNull { o ->
            val type = o.optString("type")
            if (type != "movie" && type != "show") return@mapNotNull null
            title(type, o.optJSONObject(type))?.let { Listed(it, instant(o.optString("listed_at"))) }
        }.sortedByDescending { it.listedAt ?: Instant.EPOCH }

    private fun idsBody(item: Title): JSONObject =
        JSONObject().put(if (item.isMovie) "movies" else "shows",
            JSONArray().put(JSONObject().put("ids", JSONObject().put("trakt", item.trakt))))

    suspend fun addToWatchlist(item: Title) { post("/sync/watchlist", idsBody(item)) }
    suspend fun removeFromWatchlist(item: Title) { post("/sync/watchlist/remove", idsBody(item)) }

    // ---------------------------------------------------------------- Marking watched

    suspend fun markEpisode(ep: Episode) {
        post("/sync/history", JSONObject().put("episodes",
            JSONArray().put(JSONObject().put("ids", JSONObject().put("trakt", ep.trakt)))))
    }

    suspend fun markMovie(movie: Title) { post("/sync/history", idsBody(movie)) }

    // ---------------------------------------------------------------- Search

    suspend fun search(query: String): List<Title> =
        JSONArray(get("/search/movie,show?extended=full&limit=25&query=${Net.enc(query)}")).objects().mapNotNull { o ->
            val type = o.optString("type")
            title(type, o.optJSONObject(type))
        }

    /** The Trakt entry for a TMDB id (used when searching in Hebrew through TMDB). */
    suspend fun byTmdb(tmdb: Int, movie: Boolean): Title? {
        val type = if (movie) "movie" else "show"
        return JSONArray(get("/search/tmdb/$tmdb?type=$type&extended=full")).objects()
            .firstNotNullOfOrNull { title(type, it.optJSONObject(type)) }
    }

    companion object {
        private const val API = "https://api.trakt.tv"
    }
}
