package com.abhinavxt.newsforge.core.notify

import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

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
        val many = (1..9).map { story(id = "$it", named = listOf("S$it")).copy(clusterId = "c$it") }
        val all = NotificationPolicy.select(many, many.associate { it.symbols.single() to WatchTier.WATCHING }, emptySet(), AlertSettings(), noon, false)
        assertEquals(AlertSettings().maxPerSync, all.size)
    }

    private val wordings = listOf(
        "Acme reports cyber incident", "Acme shares fall after cyberattack", "Hackers hit Acme", "Acme services hit by outage",
    ).mapIndexed { i, title -> story(title, id = "$i").copy(clusterId = "c$i") }

    @Test
    fun `one incident in many wordings rings once in a sync`() {
        val alert = select(*wordings.toTypedArray()).single()
        assertEquals(listOf("ACME"), alert.incidentOnlyFor)
    }

    private fun later(hours: Int, stories: List<AlertCandidate>, both: Map<String, WatchTier> = mapOf("ACME" to WatchTier.WATCHING)): List<Alert> {
        val rang = select(wordings[0]).single()
        val at = noon + hours * 3_600_000L
        return NotificationPolicy.select(
            stories.map { it.copy(publishedAt = at) }, both, NotificationPolicy.notifiedKeys(rang, noon).toSet(),
            AlertSettings(quietFrom = LocalTime.MIDNIGHT, quietUntil = LocalTime.MIDNIGHT), at, false,
        )
    }

    @Test
    fun `and once in 24 hours`() {
        assertTrue(later(1, wordings.drop(1)).isEmpty())
        assertTrue(later(23, wordings.drop(1)).isEmpty())
        assertEquals(1, later(24, wordings.drop(1)).size)
    }

    @Test
    fun `another company's incident and a story that rings anyway are not held back`() {
        val both = mapOf("ACME" to WatchTier.HOLDING, "BETA" to WatchTier.WATCHING)
        val shared = story("Hackers hit Acme and Beta", named = listOf("ACME", "BETA"), id = "9").copy(clusterId = "c9")
        val alert = later(1, listOf(shared), both).single()
        assertEquals("BETA", alert.subject)
        assertEquals(listOf("BETA"), alert.incidentOnlyFor)

        val order = story("SEBI fines Acme over cyber incident", id = "8").copy(clusterId = "c8", category = Category.REGULATORY)
        assertEquals(emptyList<String>(), later(1, listOf(order)).single().incidentOnlyFor)
        assertEquals(2, select(wordings[0], order).size)
        assertEquals(listOf("c8"), NotificationPolicy.notifiedKeys(later(1, listOf(order)).single(), noon))
    }

    @Test
    fun `the morning digest tells of it once too`() {
        val digest = NotificationPolicy.digest(wordings, mapOf("ACME" to WatchTier.WATCHING), emptySet(), AlertSettings(), noon)
        assertEquals(1, digest.size)
    }
}
