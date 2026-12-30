package com.peretz.barkanwatch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class ImportRulesTest {
    private val asOf = LocalDate.of(2026, 12, 30)
    private val old = LocalDate.of(2020, 1, 1)
    private fun seasons(vararg sizes: Int) = sizes.flatMapIndexed { i, n -> (1..n).map { Ep(i + 1, it, old) } }
    private fun eps(s: String) = ImportRules.parseEpisodes(s)

    @Test fun everythingWatched() {
        assertEquals(16, ImportRules.resolve(WatchedRule(16), seasons(8, 8), asOf)?.size)
        assertEquals("a special was marked too", 16, ImportRules.resolve(WatchedRule(17), seasons(8, 8), asOf)?.size)
        assertNull("one episode was skipped", ImportRules.resolve(WatchedRule(15), seasons(8, 8), asOf))
    }

    @Test fun episodesAfterTheReadingAreLeftOut() {
        val list = seasons(8) + Ep(2, 1, asOf) + Ep(2, 2, asOf.plusDays(5)) + Ep(2, 3, null)
        assertEquals(eps("1x1-8"), ImportRules.resolve(WatchedRule(8), list, asOf))
        assertEquals(eps("1x1-8,2x1"), ImportRules.resolve(WatchedRule(9), list, asOf))
    }

    @Test fun partlyWatched() {
        assertEquals(eps("1x1-10"), ImportRules.resolve(WatchedRule(10, before = 2 to 1), seasons(10, 10), asOf))
        assertNull(ImportRules.resolve(WatchedRule(9, before = 2 to 1), seasons(10, 10), asOf))
        assertEquals(eps("1x1-4"), ImportRules.resolve(WatchedRule(4, not = setOf(1 to 5)), seasons(5), asOf))
        assertEquals(eps("1x18,1x20"), ImportRules.resolve(WatchedRule(2, only = eps("1x18,1x20")), seasons(22), asOf))
        assertNull(ImportRules.resolve(WatchedRule(1, only = setOf(9 to 9)), seasons(22), asOf))
    }

    @Test fun parsing() {
        assertEquals(116, eps("1x1-20,2x1-17,9x1-39,10x1-40")?.size)
        assertNull(ImportRules.parseEpisode("S06"))
        assertNull(eps("1x5-2"))
    }
}
