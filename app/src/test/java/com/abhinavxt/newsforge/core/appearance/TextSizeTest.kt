package com.abhinavxt.newsforge.core.appearance

import org.junit.Assert.assertEquals
import org.junit.Test

class TextSizeTest {

    @Test
    fun `every stored name reads back as itself`() {
        for (size in TextSize.entries) assertEquals(size, TextSize.parse(size.name))
    }

    @Test
    fun `no name or an unknown one is the default`() {
        assertEquals(TextSize.DEFAULT, TextSize.parse(null))
        assertEquals(TextSize.DEFAULT, TextSize.parse(""))
        assertEquals(TextSize.DEFAULT, TextSize.parse("HUGE"))
    }

    @Test
    fun `steps run from smallest to largest around an unchanged default`() {
        val factors = TextSize.entries.map { it.factor }
        assertEquals(listOf(0.80f, 0.90f, 1.0f, 1.15f), factors)
    }

    @Test
    fun `the choice multiplies the system scale`() {
        assertEquals(1.0f, TextSize.scale(1.0f, TextSize.DEFAULT), DELTA)
        assertEquals(0.8f, TextSize.scale(1.0f, TextSize.SMALLEST), DELTA)
        assertEquals(1.17f, TextSize.scale(1.3f, TextSize.SMALLER), DELTA)
        assertEquals(1.495f, TextSize.scale(1.3f, TextSize.LARGER), DELTA)
    }

    @Test
    fun `the result is clamped at both ends`() {
        assertEquals(2.0f, TextSize.scale(2.0f, TextSize.LARGER), DELTA)
        assertEquals(0.7f, TextSize.scale(0.85f, TextSize.SMALLEST), DELTA)
    }

    private companion object {
        const val DELTA = 0.0001f
    }
}
