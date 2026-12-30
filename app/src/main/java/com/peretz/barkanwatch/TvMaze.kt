package com.peretz.barkanwatch

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.URL
import java.time.Instant
import javax.net.ssl.HttpsURLConnection

class TvMazeException(message: String) : Exception(message)

/**
 * TVmaze (https://www.tvmaze.com/api).
 * - The public part (no key) gives air dates, so the app knows about new episodes even when Trakt is late.
 * - The user part needs a TVmaze Premium account: the user name and the API key from the TVmaze dashboard.
 *   It is used to copy what was watched on Trakt to TVmaze.
 * TVmaze allows about 20 calls in 10 seconds, so calls are spaced out.
 */
class TvMaze(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("tvmaze", Context.MODE_PRIVATE)

    var user: String
        get() = prefs.getString("user", "") ?: ""
        set(v) = prefs.edit().putString("user", v.trim()).apply()
    var apiKey: String
        get() = prefs.getString("key", "") ?: ""
        set(v) = prefs.edit().putString("key", v.trim()).apply()
    val connected get() = user.isNotBlank() && apiKey.isNotBlank()

    /** A line about the last sync, for the settings screen. */
    var status: String
        get() = prefs.getString("status", "") ?: ""
        set(v) = prefs.edit().putString("status", v).apply()

    /** Copy Trakt to TVmaze automatically (off unless the user turns it on: it can also remove marks on TVmaze). */
    var syncOn: Boolean
        get() = prefs.getBoolean("sync_on", false)
        set(v) = prefs.edit().putBoolean("sync_on", v).apply()

    /** Progress or result of the import from TVmaze, for the settings screen. */
    var importStatus: String
        get() = prefs.getString("import_status", "") ?: ""
        set(v) = prefs.edit().putString("import_status", v).apply()

    fun disconnect() = prefs.edit().remove("user").remove("key").remove("status").remove("sync_on").apply()

    // ---------------------------------------------------------------- HTTP

    private data class Reply(val code: Int, val body: String)

    private suspend fun call(method: String, url: String, body: JSONObject? = null, auth: Boolean = false): Reply = gate.withLock {
        delay(550) // one call at a time, spaced out: stay under the rate limit
        withContext(Dispatchers.IO) {
            var reply = once(method, url, body, auth)
            if (reply.code == 429) { delay(10_000); reply = once(method, url, body, auth) }
            reply
        }
    }

    private fun once(method: String, url: String, body: JSONObject?, auth: Boolean): Reply {
        val conn = URL(url).openConnection() as? HttpsURLConnection ?: throw TvMazeException("HTTPS only")
        try {
            conn.requestMethod = method
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "BarkanWatch/${BuildConfig.VERSION_NAME}")
            conn.setRequestProperty("Accept", "application/json")
            if (auth) {
                val token = Base64.encodeToString("$user:$apiKey".toByteArray(), Base64.NO_WRAP)
                conn.setRequestProperty("Authorization", "Basic $token")
            }
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            return Reply(code, stream?.bufferedReader()?.use { it.readText().take(5_000_000) } ?: "")
        } finally {
            conn.disconnect()
        }
    }

    private fun userError(code: Int): TvMazeException = TvMazeException(
        when (code) {
            401 -> "TVmaze דחה את שם המשתמש או את המפתח. בדוק אותם בהגדרות."
            403 -> "TVmaze: הסנכרון דורש מנוי Premium."
            else -> "שגיאה $code מ-TVmaze."
        }
    )

    // ---------------------------------------------------------------- Public data

    /** The TVmaze id of a Trakt show (by TheTVDB or IMDb id), cached. Null when TVmaze doesn't know it. */
    suspend fun showId(show: Title): Int? {
        val key = "id_${show.trakt}"
        if (prefs.contains(key)) return prefs.getInt(key, 0).takeIf { it > 0 }
        val tries = listOfNotNull(
            show.tvdb?.let { "thetvdb=$it" },
            show.imdb.takeIf { it.isNotBlank() }?.let { "imdb=$it" },
        )
        for (q in tries) {
            val r = call("GET", "$API/lookup/shows?$q")
            if (r.code == 200) {
                val id = runCatching { JSONObject(r.body).optInt("id") }.getOrDefault(0)
                if (id > 0) { prefs.edit().putInt(key, id).apply(); return id }
            }
            if (r.code != 404) return null // a passing error: don't remember "not found"
        }
        prefs.edit().putInt(key, 0).apply()
        return null
    }

    /** Shows by name (any language TVmaze knows): (name, TheTVDB id, IMDb id), best first. */
    suspend fun searchShows(q: String): List<Triple<String, Int?, String?>> {
        val r = call("GET", "$API/search/shows?q=${java.net.URLEncoder.encode(q, "UTF-8")}")
        if (r.code != 200) return emptyList()
        val a = JSONArray(r.body)
        return (0 until a.length()).mapNotNull { showInfo(a.optJSONObject(it)?.optJSONObject("show")) }.take(6)
    }

    data class Airing(val season: Int, val number: Int, val name: String, val airs: Instant?)
    data class Schedule(val previous: Airing?, val next: Airing?)

    private fun airing(o: JSONObject?): Airing? {
        o ?: return null
        val n = o.optInt("number").takeIf { it > 0 } ?: return null
        return Airing(o.optInt("season"), n, o.optString("name").takeIf { it != "null" } ?: "",
            o.optString("airstamp").takeIf { it.isNotBlank() && it != "null" }?.let { runCatching { Instant.parse(it) }.getOrNull() })
    }

    /** The last aired and the next episode of a show, by TVmaze (kept for 3 hours). */
    suspend fun schedule(show: Title): Schedule? {
        cache[show.trakt]?.let { (at, s) -> if (System.currentTimeMillis() - at < 3 * 3_600_000L) return s }
        val id = showId(show) ?: return null
        val r = call("GET", "$API/shows/$id?embed[]=previousepisode&embed[]=nextepisode")
        if (r.code != 200) return null
        val e = JSONObject(r.body).optJSONObject("_embedded")
        val s = Schedule(airing(e?.optJSONObject("previousepisode")), airing(e?.optJSONObject("nextepisode")))
        cache[show.trakt] = System.currentTimeMillis() to s
        return s
    }

    /** (season, number) to TVmaze episode id for every episode of a show. */
    private suspend fun episodeIds(showId: Int): Map<Pair<Int, Int>, Int> {
        val r = call("GET", "$API/shows/$showId/episodes")
        if (r.code != 200) return emptyMap()
        val a = JSONArray(r.body)
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .filter { it.optInt("number") > 0 }
            .associate { (it.optInt("season") to it.optInt("number")) to it.optInt("id") }
    }

    // ---------------------------------------------------------------- Import from a file (no account needed)

    class ShowEpisodes(val tvdb: Int?, val imdb: String?, val episodes: List<Ep>)

    /** A show's ids and its episodes, without specials. Null when TVmaze has no such show. */
    suspend fun showEpisodes(id: Int): ShowEpisodes? {
        val r = call("GET", "$API/shows/$id?embed=episodes")
        if (r.code == 404) return null
        if (r.code != 200) throw TvMazeException("שגיאה ${r.code} מ-TVmaze.")
        val o = JSONObject(r.body)
        val a = o.optJSONObject("_embedded")?.optJSONArray("episodes") ?: JSONArray()
        val (_, tvdb, imdb) = showInfo(o) ?: return null
        return ShowEpisodes(tvdb, imdb, (0 until a.length()).mapNotNull { a.optJSONObject(it) }
            .filter { it.optInt("number") > 0 }
            .map { Ep(it.optInt("season"), it.optInt("number"), runCatching { java.time.LocalDate.parse(it.optString("airdate")) }.getOrNull()) })
    }

    // ---------------------------------------------------------------- Import to Trakt (Premium)

    /** A show from the TVmaze account: followed, and/or with episodes marked as watched. */
    data class Imported(
        val id: Int, val name: String, val tvdb: Int?, val imdb: String?,
        val followed: Boolean, val watched: List<Triple<Int, Int, Instant?>>,
    )

    private fun showInfo(o: JSONObject?): Triple<String, Int?, String?>? {
        o ?: return null
        val ext = o.optJSONObject("externals")
        return Triple(
            o.optString("name").ifBlank { "?" },
            ext?.optInt("thetvdb")?.takeIf { it > 0 },
            ext?.optString("imdb")?.takeIf { it.startsWith("tt") },
        )
    }

    /** Reads the followed shows and the episodes marked as watched from the TVmaze account. */
    suspend fun readAccount(progress: (String) -> Unit): Pair<List<Imported>, Int> {
        if (!connected) throw TvMazeException("TVmaze לא מחובר.")
        progress("קורא את הסדרות שבמעקב...")
        val follows = call("GET", "$API/v1/user/follows/shows?embed=show", auth = true)
        if (follows.code != 200) throw userError(follows.code)
        val info = HashMap<Int, Triple<String, Int?, String?>>()
        val followed = HashSet<Int>()
        JSONArray(follows.body).let { a ->
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                val id = o.optInt("show_id").takeIf { it > 0 } ?: continue
                followed += id
                showInfo(o.optJSONObject("_embedded")?.optJSONObject("show"))?.let { info[id] = it }
            }
        }

        progress("קורא את הפרקים שסימנת...")
        val marks = call("GET", "$API/v1/user/episodes?embed=episode", auth = true)
        if (marks.code != 200) throw userError(marks.code)
        data class Mark(val episode: Int, val at: Instant?, var show: Int?, var season: Int?, var number: Int?)
        val list = ArrayList<Mark>()
        JSONArray(marks.body).let { a ->
            for (i in 0 until a.length()) {
                val o = a.optJSONObject(i) ?: continue
                if (o.optInt("type") != WATCHED) continue
                val at = o.optLong("marked_at").takeIf { it > 0 }?.let { Instant.ofEpochSecond(it) }
                val ep = o.optJSONObject("_embedded")?.optJSONObject("episode")
                val showHref = ep?.optJSONObject("_links")?.optJSONObject("show")?.optString("href").orEmpty()
                list += Mark(
                    o.optInt("episode_id"), at,
                    showHref.substringAfterLast('/').toIntOrNull(),
                    ep?.optInt("season")?.takeIf { it > 0 },
                    ep?.optInt("number")?.takeIf { it > 0 },
                )
            }
        }

        // Marks without their show or numbers: look them up in the episode lists of the followed shows
        if (list.any { it.show == null || it.season == null || it.number == null }) {
            val byId = HashMap<Int, Mark>().apply { list.forEach { put(it.episode, it) } }
            for (show in followed) {
                if (byId.values.none { it.show == null || it.season == null }) break
                val r = call("GET", "$API/shows/$show/episodes")
                if (r.code != 200) continue
                val a = JSONArray(r.body)
                for (i in 0 until a.length()) {
                    val e = a.optJSONObject(i) ?: continue
                    byId[e.optInt("id")]?.let { m -> m.show = show; m.season = e.optInt("season"); m.number = e.optInt("number") }
                }
            }
        }
        val unknown = list.count { it.show == null || it.season == null || it.number == null }
        val good = list.filter { it.show != null && it.season != null && it.number != null && it.number!! > 0 }

        // Names and ids of shows that are watched but not followed
        val showIds = followed + good.map { it.show!! }
        for (id in showIds) {
            if (id in info) continue
            progress("קורא פרטי סדרות (${info.size}/${showIds.size})...")
            val r = call("GET", "$API/shows/$id")
            if (r.code == 200) showInfo(JSONObject(r.body))?.let { info[id] = it }
        }
        val byShow = good.groupBy { it.show!! }
        val shows = showIds.mapNotNull { id ->
            val (name, tvdb, imdb) = info[id] ?: return@mapNotNull null
            Imported(id, name, tvdb, imdb, id in followed,
                byShow[id].orEmpty().map { Triple(it.season!!, it.number!!, it.at) }.distinctBy { it.first to it.second })
        }.sortedBy { it.name }
        return shows to unknown
    }

    // ---------------------------------------------------------------- User (Premium)

    /** Checks the user name and key. Throws with a message the user can act on. */
    suspend fun test() {
        val r = call("GET", "$API/v1/user/follows/shows", auth = true)
        if (r.code != 200) throw userError(r.code)
    }

    /**
     * Copies what was watched on Trakt to TVmaze: marks the missing episodes as watched, removes the
     * watched mark from episodes that are no longer watched on Trakt (only in shows watched on Trakt),
     * and follows running shows. Returns a summary line.
     */
    suspend fun sync(shows: List<Pair<Title, Set<Pair<Int, Int>>>>): String {
        if (!connected) throw TvMazeException("TVmaze לא מחובר.")
        val marks = call("GET", "$API/v1/user/episodes", auth = true)
        if (marks.code != 200) throw userError(marks.code)
        val watched = HashSet<Int>()
        JSONArray(marks.body).let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.let { if (it.optInt("type") == WATCHED) watched += it.optInt("episode_id") }
        }
        val follows = call("GET", "$API/v1/user/follows/shows", auth = true)
        val followed = HashSet<Int>()
        if (follows.code == 200) JSONArray(follows.body).let { a ->
            for (i in 0 until a.length()) a.optJSONObject(i)?.optInt("show_id")?.let { followed += it }
        }

        var added = 0; var removed = 0; var missing = 0; var newFollows = 0
        for ((show, seen) in shows) {
            val id = showId(show)
            if (id == null) { missing++; continue }
            val running = show.status != "ended" && show.status != "canceled"
            if (running && id !in followed) {
                if (call("PUT", "$API/v1/user/follows/shows/$id", auth = true).code in 200..299) newFollows++
            }
            val ids = episodeIds(id)
            if (ids.isEmpty()) continue
            val want = seen.mapNotNull { ids[it] }.toSet()
            val now = Instant.now().epochSecond
            for (ep in want - watched) {
                val body = JSONObject().put("episode_id", ep).put("marked_at", now).put("type", WATCHED)
                val r = call("PUT", "$API/v1/user/episodes/$ep", body, auth = true)
                if (r.code in 200..299) added++ else if (r.code == 401 || r.code == 403) throw userError(r.code)
            }
            for (ep in (ids.values.toSet() intersect watched) - want) {
                if (call("DELETE", "$API/v1/user/episodes/$ep", auth = true).code in 200..299) removed++
            }
        }
        return buildList {
            add(if (added == 0 && removed == 0) "הכל מסונכרן" else "סומנו $added פרקים" + if (removed > 0) ", הוסרו $removed" else "")
            if (newFollows > 0) add("נוספו $newFollows סדרות למעקב")
            if (missing > 0) add("$missing סדרות לא נמצאו ב-TVmaze")
        }.joinToString(". ")
    }

    companion object {
        private const val API = "https://api.tvmaze.com"
        private val gate = Mutex()
        private val cache = java.util.concurrent.ConcurrentHashMap<Int, Pair<Long, Schedule>>()
        private const val WATCHED = 0 // episode mark types: 0 watched, 1 acquired, 2 skipped
    }
}
