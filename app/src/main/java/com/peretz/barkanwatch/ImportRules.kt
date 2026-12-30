package com.peretz.barkanwatch

import java.time.LocalDate

/** An episode of a show, as TVmaze lists it. */
data class Ep(val season: Int, val number: Int, val aired: LocalDate?)

/**
 * What the import file says was watched in one show. [count] is how many episodes were marked in the
 * account; it is compared with the episode list, so a wrong guess is reported and never marked.
 */
data class WatchedRule(
    val count: Int,
    val before: Pair<Int, Int>? = null,             // everything before this episode
    val not: Set<Pair<Int, Int>>? = null,           // everything except these
    val only: Set<Pair<Int, Int>>? = null,          // exactly these
)

object ImportRules {
    /** Specials are counted in the account but aren't in the episode list, so a few extra are fine. */
    private const val SPECIALS = 4

    fun parseEpisode(s: String): Pair<Int, Int>? {
        val (a, b) = s.trim().split("x").takeIf { it.size == 2 } ?: return null
        return (a.toIntOrNull() ?: return null) to (b.toIntOrNull() ?: return null)
    }

    /** "1x1-8,2x3" to pairs. A range stays inside one season. */
    fun parseEpisodes(s: String): Set<Pair<Int, Int>>? {
        val out = LinkedHashSet<Pair<Int, Int>>()
        for (part in s.split(",")) {
            val ends = part.split("-")
            val first = parseEpisode(ends[0]) ?: return null
            val last = if (ends.size == 1) first.second else ends[1].trim().toIntOrNull() ?: return null
            if (last < first.second) return null
            for (n in first.second..last) out += first.first to n
        }
        return out
    }

    /** The watched episodes, or null when the count doesn't fit the episode list. */
    fun resolve(rule: WatchedRule, episodes: List<Ep>, asOf: LocalDate): Set<Pair<Int, Int>>? {
        val all = episodes.filter { it.number > 0 }
        rule.only?.let { only ->
            val known = all.map { it.season to it.number }.toSet()
            return only.takeIf { it.isNotEmpty() && known.containsAll(it) }
        }
        // An episode that came out on the day of the reading may or may not have been listed then
        for (last in listOf(asOf, asOf.minusDays(1))) {
            val aired = all.filter { it.aired != null && !it.aired.isAfter(last) }.map { it.season to it.number }.toSet()
            val set = when {
                rule.before != null -> aired.filter { (s, n) ->
                    s < rule.before.first || (s == rule.before.first && n < rule.before.second)
                }.toSet()
                rule.not != null -> aired - rule.not
                else -> aired
            }
            if (set.isNotEmpty() && rule.count - set.size in 0..SPECIALS) return set
        }
        return null
    }
}
