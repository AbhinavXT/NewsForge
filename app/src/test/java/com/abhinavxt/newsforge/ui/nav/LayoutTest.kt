package com.abhinavxt.newsforge.ui.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutTest {

    private val symbol = Detail.Symbol("TATASTEEL")
    private val reader = Detail.Reader("https://example.com/story")
    private val lists = listOf(Detail.Scans(), Detail.Scans("custom:1"), Detail.Lists(), Detail.Research, Detail.Rankings, Detail.WeeklyReview)

    @Test
    fun widthClassesChangeAt600And840() {
        assertEquals(WidthClass.COMPACT, widthClass(599))
        assertEquals(WidthClass.MEDIUM, widthClass(600))
        assertEquals(WidthClass.MEDIUM, widthClass(839))
        assertEquals(WidthClass.EXPANDED, widthClass(840))
    }

    @Test
    fun onlyACompactWindowKeepsTheDock() {
        assertFalse(usesRail(WidthClass.COMPACT))
        assertTrue(usesRail(WidthClass.MEDIUM))
        assertTrue(usesRail(WidthClass.EXPANDED))
    }

    @Test
    fun homeAndMarketsRootsSplitWithAStockOrArticle() {
        for (tab in listOf(Tab.HOME, Tab.NEWS)) {
            for (top in listOf(symbol, reader)) {
                assertEquals(-1 to 0, panes(tab, listOf(top), 840, 480))
            }
        }
    }

    @Test
    fun otherTabRootsDoNotSplit() {
        for (tab in listOf(Tab.CALENDAR, Tab.DESK, Tab.PORTFOLIO)) {
            assertNull(panes(tab, listOf(symbol), 1280, 800))
        }
    }

    @Test
    fun everyListScreenSplitsOnAnyTab() {
        for (tab in Tab.entries) {
            for (list in lists) {
                assertEquals("$tab $list", 0 to 1, panes(tab, listOf(list, symbol), 1280, 800))
                assertEquals("$tab $list", 1 to 2, panes(tab, listOf(Detail.Tools, list, reader), 1280, 800))
            }
        }
    }

    @Test
    fun aScreenThatIsNotAListBeneathKeepsOnePane() {
        assertNull(panes(Tab.HOME, listOf(Detail.Today, symbol), 1280, 800))
        assertNull(panes(Tab.HOME, listOf(symbol, reader), 1280, 800))
    }

    @Test
    fun onlyAStockOrArticleOnTopSplits() {
        assertNull(panes(Tab.HOME, listOf(symbol, Detail.Chart("TATASTEEL")), 1280, 800))
        assertNull(panes(Tab.HOME, listOf(Detail.Settings), 1280, 800))
        assertNull(panes(Tab.HOME, listOf(Detail.Scans()), 1280, 800))
    }

    @Test
    fun aTabRootAloneIsOnePane() {
        for (tab in Tab.entries) assertNull(panes(tab, emptyList(), 1280, 800))
    }

    @Test
    fun narrowOrShortWindowsKeepOnePane() {
        assertNull(panes(Tab.HOME, listOf(symbol), 839, 800))
        // A phone on its side is wide enough but too short.
        assertNull(panes(Tab.HOME, listOf(symbol), 915, 412))
        assertNull(panes(Tab.HOME, listOf(symbol), 1280, 479))
        assertEquals(-1 to 0, panes(Tab.HOME, listOf(symbol), 1280, 480))
    }

    @Test
    fun chartsGridsAndTablesUseTheWholeWidth() {
        val wide = listOf(
            Detail.Chart("INFY"), Detail.Heatmap, Detail.Options(), Detail.Board,
            Detail.Compare(), Detail.Scans(),
        )
        for (detail in wide) assertFalse("$detail", capsWidth(Tab.NEWS, detail))
        assertFalse(capsWidth(Tab.DESK, null))
    }

    @Test
    fun readingScreensAreCapped() {
        for (tab in Tab.entries - Tab.DESK) assertTrue("$tab", capsWidth(tab, null))
        for (detail in listOf(symbol, reader, Detail.Settings, Detail.Today)) {
            assertTrue("$detail", capsWidth(Tab.DESK, detail))
        }
    }

    @Test
    fun returningToAScreenInTheStackDropsWhatWasOpenedOverIt() {
        val open = NavState(Tab.HOME, mapOf(Tab.CALENDAR to listOf(Detail.WeeklyReview, symbol)))
        val back = Nav.returnTo(open, Tab.CALENDAR, Detail.WeeklyReview)
        assertEquals(Tab.CALENDAR, back.tab)
        assertEquals(listOf(Detail.WeeklyReview), back.stacks[Tab.CALENDAR])
        assertEquals(back.stacks, Nav.returnTo(NavState(), Tab.CALENDAR, Detail.WeeklyReview).stacks)
    }

    @Test
    fun theDocksTextStopsSoonerOnANarrowPhone() {
        assertEquals(1.25f, dockFontCap(360f, 6, 1.25f), 0.001f)
        assertEquals(1.11f, dockFontCap(320f, 6, 1.25f), 0.005f)
    }
}
