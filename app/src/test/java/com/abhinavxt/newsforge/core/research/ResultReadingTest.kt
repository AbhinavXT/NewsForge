package com.abhinavxt.newsforge.core.research

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class ResultReadingTest {
    private fun read(salesThen: Double?, profitThen: Double?, salesNow: Double?, profitNow: Double?) =
        ResultReadings.of(listOf(Quarter("Sep 2025", salesThen, profitThen), Quarter("Jun 2026", 1.0, 1.0), Quarter("Sep 2026", salesNow, profitNow)))

    @Test
    fun smallMovesAreNotCalledGrowthAndNoLossIsNotAProfit() {
        assertEquals("Profit grew on flat sales" to true, read(1000.0, 100.0, 985.0, 103.0)!!.let { it.text to it.good })
        assertEquals("Profit grew on flat sales" to true, read(1000.0, 100.0, 1015.0, 130.0)!!.let { it.text to it.good })
        assertEquals("Broke even, after a loss a year ago", read(100.0, -5.0, 100.0, 0.0)!!.text)
        assertEquals("Made a loss, after breaking even a year ago", read(100.0, 0.0, 100.0, -5.0)!!.text)
    }

    @Test
    fun saysWhatHappenedInOneLine() {
        assertEquals("Profit grew faster than sales" to true, read(100.0, 10.0, 110.0, 13.0)!!.let { it.text to it.good })
        assertEquals("Sales grew but profit fell" to false, read(100.0, 10.0, 130.0, 9.0)!!.let { it.text to it.good })
        assertEquals("Profit grew even though sales fell", read(100.0, 10.0, 90.0, 12.0)!!.text)
        assertEquals("Sales and profit both fell", read(100.0, 10.0, 90.0, 8.0)!!.text)
        assertEquals("Profit fell on flat sales", read(100.0, 10.0, 100.0, 8.0)!!.text)
        assertEquals("Profit about the same as a year ago", read(100.0, 10.0, 101.0, 10.1)!!.text)
    }

    @Test
    fun lossesAreNotGivenAGrowthRate() {
        val back = read(100.0, -10.0, 110.0, 5.0)!!
        assertEquals("Back in profit, from a loss a year ago", back.text)
        assertNull(back.profitYoY)
        assertEquals("Made a loss, from a profit a year ago", read(100.0, 10.0, 110.0, -1.0)!!.text)
        assertEquals("Still losing money, but less than a year ago", read(100.0, -10.0, 110.0, -4.0)!!.text)
    }

    @Test
    fun aMissingYearAgoQuarterGivesNoReading() {
        assertNull(ResultReadings.of(listOf(Quarter("Jun 2026", 1.0, 1.0), Quarter("Sep 2026", 2.0, 2.0))))
        assertNull(read(100.0, null, 110.0, 5.0))
        // By name, not by position: a skipped quarter must not compare June with September.
        assertEquals(10.0, ResultReadings.lines(listOf(Quarter("Sep 2025", 100.0, 1.0), Quarter("Sep 2026", 110.0, 1.0))).last().salesYoY!!, 1e-9)
    }

    @Test
    fun knowsWhichQuarterIsBeingReported() {
        assertEquals("Sep 2026", ResultReadings.quarterReportedOn(LocalDate.of(2026, 10, 9)))
        assertEquals("Sep 2026", ResultReadings.quarterReportedOn(LocalDate.of(2026, 12, 25)))
        assertEquals("Dec 2026", ResultReadings.quarterReportedOn(LocalDate.of(2027, 1, 12)))
        assertEquals("Mar 2027", ResultReadings.quarterReportedOn(LocalDate.of(2027, 5, 30)))
    }
}
