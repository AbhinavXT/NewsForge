package com.abhinavxt.newsforge.core.filing

import org.junit.Assert.assertEquals
import org.junit.Test

class FilingCacheTest {
    private fun entry(age: Int, bytes: Long = 1) = FilingCache.Entry("f$age", bytes, 1000L - age)

    @Test
    fun theNewestThirtyStay() {
        assertEquals(listOf("f30", "f31"), FilingCache.excess((31 downTo 0).map { entry(it) }))
    }

    @Test
    fun nothingPastTheSizeStaysEvenIfSmall() {
        val held = listOf(entry(0, 60), entry(1, 30), entry(2, 20), entry(3, 1))
        assertEquals(listOf("f2", "f3"), FilingCache.excess(held, mostBytes = 100))
    }

    @Test
    fun theNewestStaysEvenWhenItAloneIsTooBig() {
        assertEquals(listOf("f1"), FilingCache.excess(listOf(entry(0, 500), entry(1, 1)), mostBytes = 100))
    }
}
