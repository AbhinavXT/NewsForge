package com.abhinavxt.newsforge.core.research

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadBudgetTest {
    @Test
    fun closesWhenSpentOrAfterTwoFailuresInARow() {
        val ten = ReadBudget(10)
        repeat(9) { ten.spent(answered = true) }
        assertTrue(ten.open)
        ten.spent(answered = true)
        assertFalse(ten.open)

        val failing = ReadBudget(10)
        failing.spent(false)
        failing.spent(true)
        failing.spent(false)
        assertTrue(failing.open)
        failing.spent(false)
        assertFalse(failing.open)
    }
}
