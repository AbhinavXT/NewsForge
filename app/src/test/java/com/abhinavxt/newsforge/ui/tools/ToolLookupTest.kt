package com.abhinavxt.newsforge.ui.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolLookupTest {

    @Test
    fun everyWordMustAppearInTitleOrBlurb() {
        // "option" is in the title, "payoff" also in the blurb; case and spacing do not matter.
        assertEquals(listOf(Tool.OPTIONS), matchingTools("  PAYOFF   option "))
        assertTrue(matchingTools("payoff zebra").isEmpty())
    }

    @Test
    fun blankQueryMatchesEverything() {
        assertEquals(Tool.entries.filter { it.shown }, matchingTools("   "))
    }

    @Test
    fun recentIsNewestFirstWithoutDuplicates() {
        val names = withRecent(withRecent(withRecent(emptyList(), Tool.ASK), Tool.WEB), Tool.ASK)
        assertEquals(listOf("ASK", "WEB"), names)
    }

    @Test
    fun recentIsCappedAtFour() {
        val names = listOf("ASK", "WEB", "IPOS", "KITE")
        assertEquals(listOf("PAPER", "ASK", "WEB", "IPOS"), withRecent(names, Tool.PAPER))
    }

    @Test
    fun unknownNamesAreIgnored() {
        assertEquals(listOf(Tool.ASK), recentTools(listOf("", "GONE", "ASK")))
    }

    @Test
    fun noIconIsSharedByMoreThanThreeTools() {
        val crowded = Tool.entries.groupBy { it.icon }.values.filter { it.size > 3 }
        assertTrue(crowded.toString(), crowded.isEmpty())
    }
}
