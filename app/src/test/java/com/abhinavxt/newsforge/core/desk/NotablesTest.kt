package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.filings.InsiderTrade
import com.abhinavxt.newsforge.core.market.DeliveryDay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class NotablesTest {

    private val today = LocalDate.of(2026, 1, 20)

    private fun trade(symbol: String, filed: Long, buy: Boolean? = true, shares: Long = 100) = InsiderTrade(
        symbol, "Co", "A Person", "Promoter", buy, if (buy == null) "Pledge" else "Buy", shares, 2e7, null, "Market", today, filed, null,
    )

    @Test
    fun `insiders are the recent trades in followed names, one notice each`() {
        val notices = Notables.insiders(
            listOf(trade("BEL", 100), trade("BEL", 101), trade("ITC", 100), trade("BEL", 5, shares = 7), trade("BEL", 100, buy = null, shares = 9)),
            followed = setOf("BEL"),
            sinceMillis = 50,
        )
        assertEquals(listOf("BEL insider buy", "BEL insider pledge"), notices.map { it.title })
        // The same filing read again tomorrow is the same key.
        assertEquals(notices.map { it.key }, Notables.insiders(listOf(trade("BEL", 200), trade("BEL", 200, buy = null, shares = 9)), setOf("BEL"), 50).map { it.key })
    }

    private fun days(lastShares: Double, lastClose: Double, on: LocalDate = today): List<DeliveryDay> =
        (6 downTo 1).map { DeliveryDay(on.minusDays(it.toLong()), 100.0, 40.0, 100.0, 100.0) } +
            DeliveryDay(on, lastShares, 60.0, lastClose, 100.0)

    @Test
    fun `a spike is twice the average on a day the price rose, on the session asked about`() {
        val notices = Notables.delivery(
            mapOf(
                "UP" to days(200.0, 101.0),
                "DOWN" to days(500.0, 99.0),
                "SMALL" to days(199.0, 101.0),
                "STALE" to days(500.0, 101.0, today.minusDays(1)),
                "NEW" to days(500.0, 101.0).takeLast(3),
            ),
            today,
        )
        assertEquals(listOf("delivery#UP#2026-01-20"), notices.map { it.key })
    }

    @Test
    fun `insider checks take held stocks every time and cover every followed one in turn`() {
        val held = listOf("H1", "H2")
        val followed = (1..9).map { "F$it" } + held
        var cursor = 0
        val seen = HashSet<String>()
        repeat(3) {
            val batch = Notables.insiderBatch(held, followed, cursor, max = 5)
            assertEquals(5, batch.symbols.size)
            assertEquals(held, batch.symbols.take(2))
            assertTrue(batch.notice != null)
            seen += batch.symbols
            cursor = batch.nextCursor
        }
        assertEquals(followed.toSet(), seen)
    }

    @Test
    fun `held stocks that fill a session take turns too, and a short list needs none`() {
        val held = (1..7).map { "H$it" }
        val first = Notables.insiderBatch(held, listOf("F1"), 0, max = 5)
        val second = Notables.insiderBatch(held, listOf("F1"), first.nextCursor, max = 5)
        assertEquals(held.toSet() + "F1", (first.symbols + second.symbols).toSet())
        val short = Notables.insiderBatch(listOf("H1"), listOf("F1"), 3, max = 5)
        assertEquals(listOf("H1", "F1"), short.symbols)
        assertEquals(null, short.notice)
    }
}
