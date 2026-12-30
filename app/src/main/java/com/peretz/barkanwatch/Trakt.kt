package com.peretz.barkanwatch

import android.content.Context
import android.net.Uri
import android.util.Base64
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
import java.security.MessageDigest
import java.security.SecureRandom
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
    val status: String = "",     // shows: "returning series", "ended", "canceled", "in production"...
    val imdb: String = "",
    val tvdb: Int? = null,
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

class TraktException(message: String) : Exception(message)

/**
 * The Trakt API (https://trakt.docs.apiary.io). Signing in uses the device flow:
 * the app shows a short code, the user approves it on trakt.tv, and the app
 * receives tokens. The password never passes through the app.
 */
class Trakt(ctx: Context) {
    private val app = ctx.applicationContext
    private val prefs = ctx.getSharedPreferences("trakt", Context.MODE_PRIVATE)
    private val clientId = BuildConfig.TRAKT_CLIENT_ID

    val configured get() = clientId.isNotBlank()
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
    private suspend fun post(path: String, body: JSONObject, mirror: Boolean = true): String = withContext(Dispatchers.IO) {
        request("POST", path, body).also {
            if (!mirror) return@also
            // Something was marked or unmarked as watched: copy it to TVmaze soon (when connected)
            if (path.startsWith("/sync/history")) TvMazeSyncWorker.soon(app)
        }
    }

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
            .put("redirect_uri", REDIRECT)
            .put("grant_type", "refresh_token")
        val r = call("POST", "/oauth/token", body, auth = false)
        if (r.code != 200) return false
        saveTokens(r.body)
        return true
    }

    // ---------------------------------------------------------------- Sign in (OAuth with PKCE)

    /**
     * The trakt.tv sign-in page. Trakt sends the browser back to [REDIRECT] with a
     * one-time code, which [finishLogin] trades for tokens together with the
     * secret verifier kept on the phone (PKCE: no client secret is needed).
     */
    fun loginUrl(): String {
        val rnd = SecureRandom()
        fun token(n: Int) = Base64.encodeToString(ByteArray(n).also { rnd.nextBytes(it) }, B64)
        val verifier = token(48)
        val state = token(16)
        prefs.edit().putString("verifier", verifier).putString("state", state).apply()
        val challenge = Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()), B64)
        return "https://trakt.tv/oauth/authorize?response_type=code" +
            "&client_id=${Net.enc(clientId)}&redirect_uri=${Net.enc(REDIRECT)}" +
            "&state=${Net.enc(state)}&code_challenge=${Net.enc(challenge)}&code_challenge_method=S256"
    }

    /** Completes the sign-in from the redirect address that Trakt opened. */
    suspend fun finishLogin(redirect: Uri): Unit = withContext(Dispatchers.IO) {
        redirect.getQueryParameter("error")?.let { throw TraktException("הגישה לא אושרה ב-Trakt ($it).") }
        val code = redirect.getQueryParameter("code") ?: throw TraktException("Trakt לא החזיר קוד התחברות.")
        val state = prefs.getString("state", null)
        if (state == null || redirect.getQueryParameter("state") != state) throw TraktException("ההתחברות לא הושלמה. נסה שוב.")
        val body = JSONObject()
            .put("code", code)
            .put("client_id", clientId)
            .put("redirect_uri", REDIRECT)
            .put("grant_type", "authorization_code")
            .put("code_verifier", prefs.getString("verifier", "") ?: "")
        val r = call("POST", "/oauth/token", body, auth = false)
        prefs.edit().remove("state").remove("verifier").apply()
        if (r.code != 200) throw TraktException("Trakt סירב להתחברות (${r.code}). בדוק את ה-Client ID ואת כתובת ה-Redirect.")
        saveTokens(r.body)
        runCatching {
            val me = JSONObject(request("GET", "/users/settings")).optJSONObject("user")
            val name = me?.optString("name")?.takeIf { it.isNotBlank() } ?: me?.optString("username") ?: ""
            prefs.edit().putString("user", name).apply()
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
            o.optString("status").takeIf { it != "null" } ?: "",
            ids.optString("imdb").takeIf { it.startsWith("tt") } ?: "",
            ids.optInt("tvdb").takeIf { it > 0 },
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

    /** A show watched to the last aired episode that is still running. */
    data class Waiting(val show: Title, val next: Episode?, val airs: Instant?, val completed: Int)

    data class UpNextResult(val next: List<UpNext>, val waiting: List<Waiting>)

    /**
     * For each show watched recently: the next unwatched episode, or, when everything
     * aired was watched and the show still runs, when the next episode comes out.
     */
    suspend fun upNext(limit: Int = 80): UpNextResult = coroutineScope {
        val shows = JSONArray(get("/sync/watched/shows?extended=full,noseasons")).objects()
            .mapNotNull { o -> title("show", o.optJSONObject("show"))?.let { it to instant(o.optString("last_watched_at")) } }
            .sortedByDescending { it.second ?: Instant.EPOCH }
            .take(limit)
        val gate = Semaphore(6)
        val results = shows.map { (show, last) ->
            async {
                gate.withPermit {
                    runCatching {
                        val o = JSONObject(get("/shows/${show.trakt}/progress/watched?hidden=false&specials=false&count_specials=false"))
                        val next = episode(o.optJSONObject("next_episode"))
                        // The show's own progress has the exact time of the last episode watched
                        val lastSeen = instant(o.optString("last_watched_at")) ?: last
                        when {
                            next != null -> UpNext(show, next, o.optInt("aired"), o.optInt("completed"), lastSeen)
                            show.status != "ended" && show.status != "canceled" -> {
                                val n = nextAiring(show)
                                Waiting(show, n?.first, n?.second, o.optInt("completed"))
                            }
                            else -> null
                        }
                    }.getOrNull()
                }
            }
        }.awaitAll()
        UpNextResult(
            // Most recently watched first
            results.filterIsInstance<UpNext>().sortedByDescending { it.lastWatched ?: Instant.EPOCH },
            results.filterIsInstance<Waiting>().sortedBy { it.airs ?: Instant.MAX },
        )
    }

    suspend fun progress(show: Title, last: Instant?): UpNext? {
        val o = JSONObject(get("/shows/${show.trakt}/progress/watched?hidden=false&specials=false&count_specials=false"))
        val next = episode(o.optJSONObject("next_episode")) ?: return null
        return UpNext(show, next, o.optInt("aired"), o.optInt("completed"), last)
    }

    /** The next episode that will air, if Trakt knows it (an empty reply means none is scheduled). */
    private suspend fun nextAiring(show: Title): Pair<Episode, Instant?>? {
        val text = get("/shows/${show.trakt}/next_episode?extended=full").trim()
        if (text.isEmpty() || !text.startsWith("{")) return null
        val o = JSONObject(text)
        val ep = episode(o) ?: return null
        return ep to instant(o.optString("first_aired"))
    }

    // ---------------------------------------------------------------- Seasons and episodes

    data class EpisodeRow(val episode: Episode, val airs: Instant?, val watched: Boolean)
    data class Season(val number: Int, val episodes: List<EpisodeRow>)

    /** All seasons of a show (no specials), each episode with whether it was watched. */
    suspend fun seasons(show: Title): List<Season> = coroutineScope {
        val list = async { get("/shows/${show.trakt}/seasons?extended=full,episodes") }
        val progress = async { get("/shows/${show.trakt}/progress/watched?hidden=false&specials=false&count_specials=false") }
        val seen = HashSet<Pair<Int, Int>>()
        JSONObject(progress.await()).optJSONArray("seasons")?.objects()?.forEach { s ->
            s.optJSONArray("episodes")?.objects()?.forEach { e ->
                if (e.optBoolean("completed")) seen += s.optInt("number") to e.optInt("number")
            }
        }
        JSONArray(list.await()).objects()
            .filter { it.optInt("number") > 0 }
            .map { s ->
                val n = s.optInt("number")
                Season(n, s.optJSONArray("episodes")?.objects().orEmpty().mapNotNull { e ->
                    episode(e)?.let { ep -> EpisodeRow(ep, instant(e.optString("first_aired")), (n to ep.number) in seen) }
                }.sortedBy { it.episode.number })
            }
            .sortedBy { it.number }
    }

    private fun seasonBody(show: Title, season: Int): JSONObject =
        JSONObject().put("shows", JSONArray().put(JSONObject()
            .put("ids", JSONObject().put("trakt", show.trakt))
            .put("seasons", JSONArray().put(JSONObject().put("number", season)))))

    suspend fun markSeason(show: Title, season: Int) { post("/sync/history", seasonBody(show, season)) }
    suspend fun unmarkSeason(show: Title, season: Int) { post("/sync/history/remove", seasonBody(show, season)) }

    /** Removes every play of the episode (the checkbox in the episode list). */
    suspend fun unmarkEpisode(ep: Episode) {
        post("/sync/history/remove", JSONObject().put("episodes",
            JSONArray().put(JSONObject().put("ids", JSONObject().put("trakt", ep.trakt)))))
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

    /** Every show watched, with the episodes watched in it as (season, episode) pairs. For the TVmaze sync. */
    suspend fun watchedEpisodes(): List<Pair<Title, Set<Pair<Int, Int>>>> =
        JSONArray(get("/sync/watched/shows?extended=full")).objects().mapNotNull { o ->
            val show = title("show", o.optJSONObject("show")) ?: return@mapNotNull null
            val seen = HashSet<Pair<Int, Int>>()
            o.optJSONArray("seasons")?.objects()?.forEach { s ->
                s.optJSONArray("episodes")?.objects()?.forEach { e -> seen += s.optInt("number") to e.optInt("number") }
            }
            show to seen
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

    // ---------------------------------------------------------------- Undo and ratings

    /** One play in the history: its id (needed to remove exactly this play) and, for a show, the episode. */
    data class Play(val id: Long, val watchedAt: Instant?, val episode: Episode?)

    private fun plays(json: String): List<Play> = JSONArray(json).objects().mapNotNull { o ->
        val id = o.optLong("id").takeIf { it > 0 } ?: return@mapNotNull null
        Play(id, instant(o.optString("watched_at")), episode(o.optJSONObject("episode")))
    }

    /** The latest play of a movie, or the latest episode watched of a show. */
    suspend fun lastPlay(item: Title): Play? =
        plays(get("/sync/history/${if (item.isMovie) "movies" else "shows"}/${item.trakt}?limit=1")).firstOrNull()

    suspend fun lastEpisodePlay(ep: Episode): Play? =
        plays(get("/sync/history/episodes/${ep.trakt}?limit=1")).firstOrNull()

    /** Removes one play from the history (only that play, not earlier viewings). */
    suspend fun removePlay(play: Play) {
        post("/sync/history/remove", JSONObject().put("ids", JSONArray().put(play.id)))
    }

    suspend fun undoEpisode(ep: Episode): Boolean = lastEpisodePlay(ep)?.let { removePlay(it); true } ?: false
    suspend fun undoMovie(movie: Title): Boolean = lastPlay(movie)?.let { removePlay(it); true } ?: false

    /** The user's rating (1 to 10) of a movie or show, or null. */
    suspend fun myRating(item: Title): Int? {
        val kind = if (item.isMovie) "movies" else "shows"
        return ratings(kind)[item.trakt]
    }

    suspend fun rate(item: Title, rating: Int) {
        val entry = JSONObject().put("rating", rating).put("ids", JSONObject().put("trakt", item.trakt))
        post("/sync/ratings", JSONObject().put(if (item.isMovie) "movies" else "shows", JSONArray().put(entry)))
    }

    suspend fun unrate(item: Title) { post("/sync/ratings/remove", idsBody(item)) }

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

    // ---------------------------------------------------------------- Import (from TVmaze)

    /** The Trakt show for a TheTVDB or IMDb id. */
    suspend fun showByIds(tvdb: Int?, imdb: String?): Title? {
        if (tvdb != null) JSONArray(get("/search/tvdb/$tvdb?type=show&extended=full")).objects()
            .firstNotNullOfOrNull { title("show", it.optJSONObject("show")) }?.let { return it }
        if (!imdb.isNullOrBlank()) JSONArray(get("/search/imdb/$imdb?type=show&extended=full")).objects()
            .firstNotNullOfOrNull { title("show", it.optJSONObject("show")) }?.let { return it }
        return null
    }

    /**
     * Marks episodes of one show as watched, each at its time ("released" when unknown).
     * Returns how many Trakt added.
     */
    suspend fun importEpisodes(show: Title, episodes: List<Triple<Int, Int, Instant?>>): Int = importEpisodes(show.trakt, episodes)

    suspend fun importEpisodes(traktId: Int, episodes: List<Triple<Int, Int, Instant?>>): Int {
        if (episodes.isEmpty()) return 0
        val seasons = JSONArray()
        episodes.groupBy { it.first }.toSortedMap().forEach { (season, eps) ->
            seasons.put(JSONObject().put("number", season).put("episodes", JSONArray().apply {
                eps.forEach { (_, n, at) -> put(JSONObject().put("number", n).put("watched_at", at?.toString() ?: "released")) }
            }))
        }
        val body = JSONObject().put("shows", JSONArray().put(JSONObject()
            .put("ids", JSONObject().put("trakt", traktId)).put("seasons", seasons)))
        val reply = JSONObject(post("/sync/history", body, mirror = false))
        return reply.optJSONObject("added")?.optInt("episodes") ?: 0
    }

    /** A show or movie by its Trakt address name (from a trakt.tv link). */
    suspend fun bySlug(slug: String, movie: Boolean): Title? = runCatching {
        val type = if (movie) "movie" else "show"
        title(type, JSONObject(get("/${type}s/${Net.enc(slug)}?extended=full")))
    }.getOrNull()

    /** Adds a show to the watchlist without starting a TVmaze sync. */
    suspend fun importToWatchlist(show: Title) { post("/sync/watchlist", idsBody(show), mirror = false) }

    /** The episodes already watched in a show, as (season, episode) pairs. */
    suspend fun watchedIn(show: Title): Set<Pair<Int, Int>> {
        val seen = HashSet<Pair<Int, Int>>()
        JSONObject(get("/shows/${show.trakt}/progress/watched?hidden=false&specials=false&count_specials=false"))
            .optJSONArray("seasons")?.objects()?.forEach { s ->
                s.optJSONArray("episodes")?.objects()?.forEach { e -> if (e.optBoolean("completed")) seen += s.optInt("number") to e.optInt("number") }
            }
        return seen
    }

    companion object {
        private const val API = "https://api.trakt.tv"
        /** Must match the Redirect uri saved in the Trakt app settings. */
        const val REDIRECT = "barkanwatch://auth"
        private const val B64 = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP
    }
}
