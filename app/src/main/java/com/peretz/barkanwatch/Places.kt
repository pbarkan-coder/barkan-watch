package com.peretz.barkanwatch

import android.content.Context
import org.json.JSONObject

/**
 * Where a title airs, as set by hand on this phone. It replaces the automatic
 * information from JustWatch when that is missing or wrong (yes is often missing).
 */
data class Places(val netflix: Boolean, val yesPlus: Boolean, val yesVod: Boolean, val other: String) {
    val isEmpty get() = !netflix && !yesPlus && !yesVod && other.isBlank()
}

class PlacesStore(ctx: Context) {
    private val prefs = ctx.getSharedPreferences("places", Context.MODE_PRIVATE)

    fun get(item: Title): Places? = prefs.getString(item.key, null)?.let { s ->
        runCatching {
            val o = JSONObject(s)
            Places(o.optBoolean("n"), o.optBoolean("p"), o.optBoolean("v"), o.optString("o"))
        }.getOrNull()
    }

    fun set(item: Title, p: Places) {
        prefs.edit().putString(item.key, JSONObject()
            .put("n", p.netflix).put("p", p.yesPlus).put("v", p.yesVod).put("o", p.other.trim()).toString()).apply()
    }

    fun clear(item: Title) = prefs.edit().remove(item.key).apply()
}
