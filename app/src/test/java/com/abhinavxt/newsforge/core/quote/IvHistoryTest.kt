package com.abhinavxt.newsforge.core.quote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class IvHistoryTest {
    private val start = LocalDate.of(2026, 1, 1)
    private fun days(n: Int) = (0 until n).map { IvDay(start.plusDays(it.toLong()), 10.0 + it) }

    @Test
    fun `no percentile until there are enough earlier days`() {
        assertNull(IvHistory.percentile(days(20)))
        assertEquals(100, IvHistory.percentile(days(21)))
        assertEquals(50, IvHistory.percentile(days(20) + IvDay(start.plusDays(30), 20.0)))
    }

    @Test
    fun `a day keeps its last reading and survives storage`() {
        val merged = IvHistory.merge(days(2), IvDay(start.plusDays(1), 30.0))
        assertEquals(listOf(10.0, 30.0), merged.map { it.iv })
        assertEquals(merged, IvHistory.decode(IvHistory.encode(merged)))
        assertEquals(emptyList<IvDay>(), IvHistory.decode(null))
    }

    @Test
    fun `skips an expiry in its last week`() {
        assertEquals("08-Jan-2026", IvHistory.expiryFor(listOf("29-Jan-2026", "06-Jan-2026", "08-Jan-2026"), start))
        assertNull(IvHistory.expiryFor(listOf("06-Jan-2026"), start))
    }
}
