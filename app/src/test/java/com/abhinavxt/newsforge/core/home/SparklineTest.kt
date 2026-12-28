package com.abhinavxt.newsforge.core.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SparklineTest {

    @Test
    fun `five closes and today's price`() {
        val line = Sparkline.of(listOf(200.0, 103.3, 101.0, 99.0, 98.0, 96.4), 96.8)!!
        assertEquals(listOf(103.3, 101.0, 99.0, 98.0, 96.4, 96.8), line.points)
        assertEquals(4, line.previousCloseIndex)
        assertEquals(SparkDirection.UP, line.direction)
        assertEquals("Five-day trend: down 6.3%, today up 0.4%", line.description)
    }

    @Test
    fun `fewer days are counted as they are`() {
        assertEquals("Two-day trend: up 10.0%, today down 8.3%", Sparkline.of(listOf(100.0, 120.0), 110.0)!!.description)
        val one = Sparkline.of(listOf(100.0), 101.0)!!
        assertEquals("Today up 1.0%", one.description)
        assertEquals(0, one.previousCloseIndex)
    }

    @Test
    fun `without a price today the dot is on the last close`() {
        val line = Sparkline.of(listOf(100.0, 110.0, 99.0), null)!!
        assertEquals(2, line.previousCloseIndex)
        assertEquals(SparkDirection.DOWN, line.direction)
        assertEquals("Two-day trend: down 1.0%", line.description)
    }

    @Test
    fun `an unchanged price is flat`() {
        val line = Sparkline.of(listOf(100.0, 100.0), 100.0)!!
        assertEquals(SparkDirection.FLAT, line.direction)
        assertEquals("Two-day trend: flat, today flat", line.description)
    }

    @Test
    fun `nothing to join gives no line`() {
        assertNull(Sparkline.of(emptyList(), 100.0))
        assertNull(Sparkline.of(listOf(100.0), null))
        assertNull(Sparkline.of(listOf(0.0, Double.NaN), 100.0))
    }
}
