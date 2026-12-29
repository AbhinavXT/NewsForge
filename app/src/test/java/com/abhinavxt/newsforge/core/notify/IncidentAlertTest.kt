package com.abhinavxt.newsforge.core.notify

import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IncidentAlertTest {

    /** Noon in India on a Tuesday: the market open, no quiet hours. */
    private val noon = 1_798_525_800_000L

    private fun story(
        title: String = "Acme reports cyber incident",
        named: List<String> = listOf("ACME"),
        symbols: List<String> = named,
        id: String = "1",
        at: Long = noon,
    ) = AlertCandidate(id, "c", title, "https://x.test/$id", "Wire", Category.OTHER, SourceTier.WIRE, at, symbols, named = named)

    private fun select(
        vararg stories: AlertCandidate,
        tier: WatchTier = WatchTier.WATCHING,
        now: Long = noon,
        levels: Map<String, CompanyAlertLevel> = emptyMap(),
    ) = NotificationPolicy.select(stories.toList(), mapOf("ACME" to tier), emptySet(), AlertSettings(), now, false, levels = levels)

    @Test
    fun `an incident at a followed stock named in the headline rings`() {
        for (tier in WatchTier.entries.filter { it != WatchTier.LEVERAGED }) {
            val alert = select(story(), tier = tier).single()
            assertEquals("ACME", alert.subject)
            assertEquals(Category.OTHER, alert.candidate.category)
            assertEquals(AlertLevel.HIGH, alert.level)
        }
    }

    @Test
    fun `it does not ring unnamed, unfollowed, as a list or as an ordinary story`() {
        assertTrue(select(story(named = emptyList(), symbols = listOf("ACME"))).isEmpty())
        assertTrue(select(story(named = listOf("BETA"))).isEmpty())
        assertTrue(select(story(named = listOf("BETA"), symbols = listOf("BETA", "ACME"))).isEmpty())
        assertTrue(select(story(named = listOf("ACME", "BETA", "GAMMA"))).isEmpty())
        assertTrue(select(story(title = "Acme shares crash")).isEmpty())
    }

    @Test
    fun `quiet hours, age, silence, grouping and the cap still apply`() {
        val night = noon + 11 * 3_600_000L
        assertTrue(select(story(at = night), now = night).isEmpty())
        assertTrue(select(story(at = noon - 4 * 3_600_000L)).isEmpty())
        assertTrue(select(story(), levels = mapOf("ACME" to CompanyAlertLevel.SILENT)).isEmpty())
        assertEquals(1, select(story(id = "1"), story(id = "2")).size)
        assertEquals(AlertSettings().maxPerSync, select(*(1..9).map { story(id = "$it").copy(clusterId = "c$it") }.toTypedArray()).size)
    }
}
