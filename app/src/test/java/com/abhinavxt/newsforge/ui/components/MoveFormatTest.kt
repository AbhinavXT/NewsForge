package com.abhinavxt.newsforge.ui.components

import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import com.abhinavxt.newsforge.ui.theme.QuoteUp
import org.junit.Assert.assertEquals
import org.junit.Test

/** The colour must agree with the text: a move that prints as zero is not a fall. */
class MoveFormatTest {

    @Test
    fun colourFollowsTheRoundedFigure() {
        assertEquals("0.00%", formatMove(-0.001))
        assertEquals(Chalk500, moveColor(-0.001))
        assertEquals(Chalk500, moveColor(0.004))
        assertEquals("▲ 0.01%", formatMove(0.006))
        assertEquals(QuoteUp, moveColor(0.006))
        assertEquals("▼ 2.47%", formatMove(-2.47))
        assertEquals(QuoteDown, moveColor(-2.47))
        // One decimal: 0.04 rounds to 0.0.
        assertEquals(Chalk500, moveColor(0.04, decimals = 1))
    }
}
