package com.abhinavxt.newsforge.core.market

import com.abhinavxt.newsforge.core.research.Holding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class EveningWrapTest {
    private val day = LocalDate.of(2026, 12, 24)

    @Test
    fun `the day's profit counts only holdings with a size and a price, and says which it missed`() {
        val w = EveningWrap.of(
            day, 0.4, listOf("A", "B", "GONE"),
            listOf(Holding("A", 10.0), Holding("C"), Holding("Z", 5.0)),
            mapOf("A" to DayMove(110.0, 10.0), "B" to DayMove(95.0, -5.0), "C" to DayMove(50.0, 1.0)), emptyList(),
        )
        assertEquals(100.0, w.dayProfit!!, 1e-9)
        assertEquals(listOf("Z"), w.unpriced)
        assertEquals(listOf("A", "B"), w.focus.map { it.first })
        assertEquals(listOf("A", "C"), w.held.map { it.first })
        assertNull(EveningWrap.of(day, null, emptyList(), listOf(Holding("A")), emptyMap(), emptyList()).dayProfit)
    }

    @Test
    fun `the newest focus list for a day replaces the older one`() {
        val first = EveningWrap.keepFocus(null, day, listOf("A", "B"))
        val again = EveningWrap.keepFocus(first, day, listOf("C"))
        val next = EveningWrap.keepFocus(again, day.plusDays(1), listOf("D"))
        assertEquals(listOf("C"), EveningWrap.focusOf(next, day))
        assertEquals(next, EveningWrap.keepFocus(next, day, emptyList()))
        assertEquals(listOf("D"), EveningWrap.focusOf(next, day.plusDays(1)))
        assertEquals(emptyList<String>(), EveningWrap.focusOf(next, day.minusDays(1)))
    }
}
