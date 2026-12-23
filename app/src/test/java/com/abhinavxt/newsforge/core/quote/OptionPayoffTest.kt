package com.abhinavxt.newsforge.core.quote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OptionPayoffTest {

    private val lot = 50

    @Test
    fun `long call loses the premium below the strike and has no cap above`() {
        val legs = listOf(OptionLeg(call = true, strike = 100.0, premium = 5.0, lots = 1))
        assertEquals(-250.0, OptionPayoff.profitAt(90.0, legs, lot), 1e-9)
        assertEquals(250.0, OptionPayoff.profitAt(110.0, legs, lot), 1e-9)
        val s = OptionPayoff.summary(legs, lot, spot = 100.0)!!
        assertNull(s.maxProfit)
        assertEquals(-250.0, s.maxLoss!!, 1e-9)
        assertEquals(listOf(105.0), s.breakevens)
        assertEquals(250.0, s.netDebit, 1e-9)
    }

    @Test
    fun `short put is capped on profit and loses down to zero`() {
        val legs = listOf(OptionLeg(call = false, strike = 100.0, premium = 4.0, lots = -1))
        val s = OptionPayoff.summary(legs, lot, spot = 100.0)!!
        assertEquals(200.0, s.maxProfit!!, 1e-9)
        // Bounded: the underlying cannot go below zero.
        assertEquals(-(100.0 - 4.0) * lot, s.maxLoss!!, 1e-9)
        assertEquals(listOf(96.0), s.breakevens)
    }

    @Test
    fun `bull call spread has both ends capped`() {
        val legs = listOf(
            OptionLeg(true, 100.0, 6.0, 1),
            OptionLeg(true, 110.0, 2.0, -1),
        )
        val s = OptionPayoff.summary(legs, lot, spot = 100.0)!!
        assertEquals(-200.0, s.maxLoss!!, 1e-9)
        assertEquals(300.0, s.maxProfit!!, 1e-9)
        assertEquals(listOf(104.0), s.breakevens)
    }

    @Test
    fun `short strangle is unlimited on the upside and has two breakevens`() {
        val legs = listOf(
            OptionLeg(true, 110.0, 3.0, -1),
            OptionLeg(false, 90.0, 2.0, -1),
        )
        val s = OptionPayoff.summary(legs, lot, spot = 100.0)!!
        assertNull(s.maxLoss)
        assertEquals(250.0, s.maxProfit!!, 1e-9)
        assertEquals(listOf(85.0, 115.0), s.breakevens)
        assertEquals(-250.0, s.netDebit, 1e-9)
    }

    @Test
    fun `curve includes the strikes so corners are exact`() {
        val legs = listOf(OptionLeg(true, 101.3, 1.0, 1))
        val curve = OptionPayoff.curve(legs, lot, 90.0, 110.0, steps = 10)
        assertEquals(true, curve.any { it.price == 101.3 })
    }
}
