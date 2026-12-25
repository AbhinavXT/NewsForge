package com.abhinavxt.newsforge.core.strategy

import com.abhinavxt.newsforge.core.quote.Candle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class FlipsTest {
    private fun bars(vararg closes: Double) = closes.mapIndexed { i, c -> Candle(i * 86_400_000L, c, c, c, c, 1.0) }
    private val up = bars(*DoubleArray(80) { 100.0 + it })
    private val down = bars(*DoubleArray(80) { 200.0 - it })
    private val watch = Watched(Strategy.PRICE_SMA, listOf(50.0))

    @Test
    fun `the first look is silent, a change is told once, and a stock with no prices keeps its state`() {
        val (first, none) = Flip.check(listOf(watch), mapOf("A" to up, "B" to up), emptyMap())
        assertTrue(none.isEmpty())
        val stored = Flip.decode(Flip.encode(first))
        assertEquals(first, stored)
        val (second, flips) = Flip.check(listOf(watch), mapOf("A" to down), stored)
        assertEquals(listOf("A" to false), flips.map { it.symbol to it.buy })
        assertTrue(Flip.check(listOf(watch), mapOf("A" to down), second).second.isEmpty())
        // B sent nothing that day; its flip is still told when it does.
        assertEquals(listOf("B"), Flip.check(listOf(watch), mapOf("B" to down), second).second.map { it.symbol })
    }

    @Test
    fun `watched strategies survive storage and bad ones are dropped`() {
        val list = listOf(watch, Watched(Strategy.SUPERTREND, Strategy.SUPERTREND.defaults))
        assertEquals(list, Watched.decode(Watched.encode(list)))
        assertEquals(emptyList<Watched>(), Watched.decode("NOPE:1;PRICE_SMA:;SMA_CROSS:50.0,20.0"))
    }
}
