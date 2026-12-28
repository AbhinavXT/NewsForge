package com.abhinavxt.newsforge.core.desk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskPinsTest {

    private val twelve = (1..DeskPins.MAX).map { "price S$it" }

    @Test fun `a line is trimmed and added at the end`() {
        assertEquals(listOf("portfolio", "price BEL"), DeskPins.add(listOf("portfolio"), "  price BEL "))
    }

    @Test fun `a line already pinned is not repeated`() {
        assertEquals(listOf("portfolio"), DeskPins.add(listOf("portfolio"), " portfolio"))
    }

    @Test fun `blank, several lines and too long are refused`() {
        for (line in listOf("", "   ", "price BEL\nportfolio", "a\rb", "x".repeat(DeskPins.MAX_LENGTH + 1))) {
            assertEquals(line, emptyList<String>(), DeskPins.add(emptyList(), line))
        }
        assertEquals(1, DeskPins.add(emptyList(), "x".repeat(DeskPins.MAX_LENGTH)).size)
    }

    @Test fun `too long is counted after trimming`() {
        assertFalse(DeskPins.tooLong("  " + "x".repeat(DeskPins.MAX_LENGTH) + "  "))
        assertTrue(DeskPins.tooLong("x".repeat(DeskPins.MAX_LENGTH + 1)))
    }

    @Test fun `twelve is the most`() {
        assertEquals(12, twelve.size)
        assertEquals(twelve, DeskPins.add(twelve, "portfolio"))
    }

    @Test fun `a pin moves one place`() {
        val pins = listOf("a", "b", "c")
        assertEquals(listOf("b", "a", "c"), DeskPins.move(pins, 1, -1))
        assertEquals(listOf("a", "c", "b"), DeskPins.move(pins, 1, 1))
    }

    @Test fun `neither end moves past itself`() {
        val pins = listOf("a", "b", "c")
        assertEquals(pins, DeskPins.move(pins, 0, -1))
        assertEquals(pins, DeskPins.move(pins, 2, 1))
        assertEquals(pins, DeskPins.move(pins, -1, 1))
        assertEquals(pins, DeskPins.move(pins, 3, -1))
    }

    @Test fun `the recent lines leave out the pinned ones, keeping their order`() {
        assertEquals(listOf("help", "news"), DeskPins.unpinned(listOf("help", "portfolio", "news"), listOf("portfolio", "price BEL")))
    }
}
