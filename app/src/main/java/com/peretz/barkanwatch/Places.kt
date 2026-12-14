package com.peretz.barkanwatch

import android.content.Context
import org.json.JSONObject

/**
 * Where a title airs, as set by hand on this phone. It replaces the automatic
 * information from JustWatch when that is missing or wrong (yes and Kan are often missing).
 */
data class Places(
    val netflix: Boolean, val yesPlus: Boolean,
    val yesVod: Boolean,              // no longer offered: counted as yes (marks saved before Keshet 12 replaced it)
    val other: String, val kan: Boolean = false, val keshet: Boolean = false,
) {
    val yes get() = yesPlus || yesVod
    val isEmpty get() = !netflix && !yes && !kan && !keshet && other.isBlank()
}

class PlacesStore(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("places", Context.MODE_PRIVATE)

    private fun parse(s: String): Places? = runCatching {
        val o = JSONObject(s)
        Places(o.optBoolean("n"), o.optBoolean("p"), o.optBoolean("v"), o.optString("o"), o.optBoolean("k"), o.optBoolean("c"))
    }.getOrNull()

    fun get(item: Title): Places? = prefs.getString(item.key, null)?.let(::parse)

    fun set(item: Title, p: Places) {
        prefs.edit().putString(item.key, JSONObject()
            .put("n", p.netflix).put("p", p.yesPlus).put("v", p.yesVod).put("k", p.kan).put("c", p.keshet).put("o", p.other.trim())
            // the title itself, so the marked titles can be listed (search by service)
            .put("t", JSONObject().put("type", item.type).put("trakt", item.trakt).put("tmdb", item.tmdb ?: 0)
                .put("slug", item.slug).put("title", item.title).put("year", item.year ?: 0))
            .toString()).apply()
    }

    fun clear(item: Title) = prefs.edit().remove(item.key).apply()

    /** Every title marked by hand (saved with this version or later), with where it airs. */
    fun all(): List<Pair<Title, Places>> = prefs.all.values.mapNotNull { v ->
        val s = v as? String ?: return@mapNotNull null
        val t = runCatching { JSONObject(s).optJSONObject("t") }.getOrNull() ?: return@mapNotNull null
        val p = parse(s) ?: return@mapNotNull null
        val trakt = t.optInt("trakt").takeIf { it > 0 } ?: return@mapNotNull null
        Title(t.optString("type"), trakt, t.optInt("tmdb").takeIf { it > 0 }, t.optString("slug"),
            t.optString("title"), t.optInt("year").takeIf { it > 0 }) to p
    }
}
