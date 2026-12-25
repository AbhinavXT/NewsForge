package com.abhinavxt.newsforge.core.plan

import org.junit.Assert.assertEquals
import org.junit.Test

class PutBackTest {

    private fun entry(id: Long) = JournalEntry(
        id = id, symbol = "S$id", setup = "Breakout", long = false, entry = 100.0, stop = 105.0, quantity = 7,
        openedAtMillis = id * 1000, exit = 90.0, closedAtMillis = id * 2000, note = "note",
        mistakes = setOf(Mistake.entries.first()), product = "MIS", charges = 12.5,
    )

    private val all = listOf(entry(1), entry(2), entry(3))

    private fun restore(list: List<JournalEntry>, e: JournalEntry, index: Int) = list.putBack(index, e) { it.id == e.id }

    @Test
    fun `a deleted entry returns whole to its place`() {
        all.forEachIndexed { index, gone ->
            val back = restore(all - gone, gone, index)
            assertEquals(all, back)
            assertEquals(all, Journal.decode(Journal.encode(back)))
        }
    }

    @Test
    fun `an entry already present is not doubled`() {
        assertEquals(all, restore(all, entry(2).copy(note = "stale"), 1))
    }

    @Test
    fun `a paper order returns with every field`() {
        val order = PaperTrade(
            id = 5, symbol = "RELIANCE", long = true, quantity = 3, entry = 1400.0, stop = 1350.0, target = 1500.0,
            openedAtMillis = 10, pending = true, limit = 1390.0, trail = 20.0, intraday = true, note = "n",
        )
        val back = emptyList<PaperTrade>().putBack(4, order) { it.id == order.id }
        assertEquals(listOf(order), PaperBook.decode(PaperBook.encode(1000.0, back)).second)
    }
}
