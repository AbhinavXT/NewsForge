package com.abhinavxt.newsforge.ui.nav

import androidx.compose.runtime.saveable.SaverScope
import com.abhinavxt.newsforge.ui.NavSaver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class NavTest {

    private val symbol = Detail.Symbol("TATASTEEL")
    private val other = Detail.Symbol("INFY")

    @Test
    fun startsOnHomeWithNothingPushed() {
        val state = NavState()
        assertEquals(Tab.HOME, state.tab)
        assertNull(state.current)
    }

    @Test
    fun pushAndPopWalkTheStack() {
        var state = Nav.push(NavState(), symbol)
        assertEquals(symbol, state.current)
        state = Nav.push(state, other)
        assertEquals(other, state.current)
        state = Nav.pop(state)!!
        assertEquals(symbol, state.current)
        state = Nav.pop(state)!!
        assertNull(state.current)
    }

    @Test
    fun pushingTheSameDestinationTwiceIsANoOp() {
        // Otherwise a double tap needs two presses of back to undo.
        val once = Nav.push(NavState(), symbol)
        assertSame(once, Nav.push(once, symbol))
    }

    @Test
    fun eachTabKeepsItsOwnStack() {
        // Open a company from the calendar, look at News, come back: you should be where
        // you left off, not at the calendar root.
        var state = Nav.pushOn(NavState(), Tab.CALENDAR, symbol)
        assertEquals(symbol, state.current)
        state = Nav.selectTab(state, Tab.NEWS)
        assertNull(state.current)
        state = Nav.selectTab(state, Tab.CALENDAR)
        assertEquals(symbol, state.current)
    }

    @Test
    fun reselectingTheCurrentTabPopsItToItsRoot() {
        var state = Nav.push(NavState(), symbol)
        state = Nav.selectTab(state, Tab.HOME)
        assertNull(state.current)
    }

    @Test
    fun selectingADifferentTabDoesNotClearTheOneYouLeft() {
        var state = Nav.push(NavState(), symbol)
        state = Nav.selectTab(state, Tab.PORTFOLIO)
        state = Nav.selectTab(state, Tab.HOME)
        assertEquals(symbol, state.current)
    }

    @Test
    fun backFromAnotherTabsRootReturnsToHome() {
        for (tab in Tab.entries - Tab.HOME) {
            assertEquals(Tab.HOME, Nav.pop(NavState(tab = tab))?.tab)
        }
    }

    @Test
    fun backAtTheHomeRootHandsOffToTheSystem() {
        // Returning a state here instead of null would trap the user in the app.
        assertNull(Nav.pop(NavState()))
    }

    @Test
    fun feedsSurvivesSaveAndRestore() {
        val state = Nav.push(Nav.push(NavState(), Detail.Settings), Detail.Feeds)
        val saved = with(NavSaver) { SaverScope { true }.save(state) }!!
        assertEquals(state, NavSaver.restore(saved))
    }

    @Test
    fun aSavedScansRouteSurvivesSaveAndRestore() {
        for (scans in listOf(Detail.Scans("custom:12"), Detail.Scans())) {
            val state = Nav.pushOn(NavState(), Tab.NEWS, scans)
            val saved = with(NavSaver) { SaverScope { true }.save(state) }!!
            assertEquals(state, NavSaver.restore(saved))
        }
    }

    @Test
    fun stateSavedWithTheOldFeedsTabStillRestores() {
        val restored = NavSaver.restore(listOf("FEEDS", "FEEDS:SYMBOL:INFY", "NEWS:SYMBOL:TATASTEEL"))
        assertEquals(NavState(Tab.HOME, mapOf(Tab.NEWS to listOf<Detail>(symbol))), restored)
    }

    @Test
    fun `settings opens over the tab it was asked from and back returns there`() {
        val from = NavState(tab = Tab.PORTFOLIO)
        val open = Nav.push(from, Detail.Settings)
        assertEquals(Detail.Settings, open.current)
        assertEquals(Tab.PORTFOLIO, Nav.pop(open)!!.tab)
        assertNull(Nav.pop(open)!!.current)
    }

    @Test
    fun `state saved on the old Settings tab opens Home`() {
        val restored = NavSaver.restore(listOf("SETTINGS", "SETTINGS:FEEDS:", "DESK:SYMBOL:INFY"))!!
        assertEquals(NavState(Tab.HOME, mapOf(Tab.DESK to listOf<Detail>(other))), restored)
        assertNull(restored.current)
    }

    @Test
    fun pushAndTabSwitchDropNoScreenState() {
        val one = Nav.push(NavState(), symbol)
        val two = Nav.push(one, other)
        assertEquals(emptySet<String>(), one.screenKeys() - two.screenKeys())
        assertEquals(emptySet<String>(), two.screenKeys() - Nav.selectTab(two, Tab.DESK).screenKeys())
    }

    @Test
    fun popDropsOnlyThePoppedScreen() {
        val state = Nav.push(Nav.push(NavState(), symbol), other)
        assertEquals(
            setOf(screenKey(Tab.HOME, 2, other)),
            state.screenKeys() - Nav.pop(state)!!.screenKeys(),
        )
    }

    @Test
    fun reselectingATabDropsItsStackButNotItsRootOrOtherTabs() {
        var state = Nav.push(NavState(), symbol)
        state = Nav.pushOn(state, Tab.DESK, symbol)
        state = Nav.push(state, other)
        assertEquals(
            setOf(screenKey(Tab.DESK, 1, symbol), screenKey(Tab.DESK, 2, other)),
            state.screenKeys() - Nav.selectTab(state, Tab.DESK).screenKeys(),
        )
    }

    @Test
    fun theSameDestinationTwiceInAStackHasTwoKeys() {
        val state = Nav.push(Nav.push(Nav.push(NavState(), symbol), other), symbol)
        assertEquals(Tab.entries.size + 3, state.screenKeys().size)
        assertEquals(
            setOf(screenKey(Tab.HOME, 3, symbol)),
            state.screenKeys() - Nav.pop(state)!!.screenKeys(),
        )
    }

    @Test
    fun `state saved by an older version restores, dropping what this one does not know`() {
        val saved = listOf("DESK", "DESK:SYMBOL:BEL", "DESK:DOSSIER:BEL", "GONE:SYMBOL:ITC", "NEWS:TODAY:", "junk")
        val restored = NavSaver.restore(saved)!!
        assertEquals(Tab.DESK, restored.tab)
        assertEquals(listOf<Detail>(Detail.Symbol("BEL")), restored.stacks[Tab.DESK])
        assertEquals(listOf<Detail>(Detail.Today), restored.stacks[Tab.NEWS])
    }

    @Test
    fun `the Zerodha login route is saved and restored`() {
        val state = NavState(Tab.NEWS, mapOf(Tab.NEWS to listOf(Detail.Kite, Detail.ZerodhaLogin)))
        val saved = with(NavSaver) { SaverScope { true }.save(state) }!!
        assertEquals(state, NavSaver.restore(saved))
    }

    @Test
    fun `the auto trader route is saved and restored`() {
        val state = NavState(Tab.NEWS, mapOf(Tab.NEWS to listOf(Detail.Tools, Detail.AutoTrader)))
        val saved = with(NavSaver) { SaverScope { true }.save(state) }!!
        assertEquals(state, NavSaver.restore(saved))
    }

    @Test
    fun `the Zerodha screen saved by an older version does not turn into a login`() {
        assertEquals(Detail.Kite, NavSaver.restore(listOf("NEWS", "NEWS:KITE:"))!!.current)
    }

    @Test
    fun openBesideReplacesTheStockOrArticleNextToAList() {
        val story = Detail.Reader("https://example.com/story")
        var state = Nav.openBeside(NavState(), symbol)
        assertEquals(listOf<Detail>(symbol), state.stacks[Tab.HOME])
        state = Nav.openBeside(state, other)
        assertEquals(listOf<Detail>(other), state.stacks[Tab.HOME])
        // A story in place of a stock and back again: still one step from the list.
        state = Nav.openBeside(state, story)
        assertEquals(listOf<Detail>(story), state.stacks[Tab.HOME])
        state = Nav.openBeside(state, symbol)
        assertEquals(listOf<Detail>(symbol), state.stacks[Tab.HOME])
    }

    @Test
    fun backAfterOpenBesideReturnsToTheList() {
        val list = Nav.pushOn(NavState(), Tab.DESK, Detail.Scans())
        val state = Nav.openBeside(Nav.openBeside(list, symbol), other)
        assertEquals(listOf(Detail.Scans(), other), state.stacks[Tab.DESK])
        assertEquals(list, Nav.pop(state))
    }

    @Test
    fun openBesidePushesWhenNoListIsDirectlyBeneath() {
        // An article opened from a stock page, then another stock: nothing is lost.
        val story = Detail.Reader("https://example.com/story")
        val deep = Nav.push(Nav.push(NavState(), symbol), story)
        assertEquals(listOf(symbol, story, other), Nav.openBeside(deep, other).stacks[Tab.HOME])

        val calendar = Nav.pushOn(NavState(), Tab.CALENDAR, symbol)
        assertEquals(listOf<Detail>(symbol, other), Nav.openBeside(calendar, other).stacks[Tab.CALENDAR])
    }

    @Test
    fun openBesidePushesAScreenThatCannotSitBesideAList() {
        val open = Nav.openBeside(NavState(), symbol)
        assertEquals(listOf(symbol, Detail.Settings), Nav.openBeside(open, Detail.Settings).stacks[Tab.HOME])
    }

    @Test
    fun openBesideOfTheScreenAlreadyOpenIsANoOp() {
        val open = Nav.openBeside(NavState(), symbol)
        assertSame(open, Nav.openBeside(open, symbol))
    }

    @Test
    fun theFeedSearchStaysThroughWhatItsResultsOpen() {
        val feed = NavState(tab = Tab.NEWS)
        assertTrue(keepsFeedSearch(feed))
        assertTrue(keepsFeedSearch(Nav.push(feed, symbol)))
        assertTrue(keepsFeedSearch(Nav.push(feed, Detail.Reader("https://example.com/a"))))
        assertTrue(keepsFeedSearch(Nav.push(feed, Detail.CatchUp)))
        assertTrue(keepsFeedSearch(Nav.push(Nav.push(feed, symbol), Detail.Chart("TATASTEEL"))))
    }

    @Test
    fun theFeedSearchGoesWithAnotherTabOrScreen() {
        val feed = NavState(tab = Tab.NEWS)
        Tab.entries.filter { it != Tab.NEWS }.forEach { assertFalse(keepsFeedSearch(Nav.selectTab(feed, it))) }
        assertFalse(keepsFeedSearch(Nav.push(feed, Detail.Today)))
        assertFalse(keepsFeedSearch(Nav.push(Nav.push(feed, Detail.Scans()), symbol)))
        // Another tab's own stock page is not the feed's.
        assertFalse(keepsFeedSearch(Nav.push(Nav.selectTab(feed, Tab.CALENDAR), symbol)))
    }

    @Test
    fun aPdfSurvivesSaveAndRestore() {
        for (filing in listOf(
            Detail.Filing("https://x.com/a:b|c.pdf?d=1|2", "Results: Q2 | FY27", "M&M"),
            Detail.Filing("https://x.com/a.pdf"),
        )) {
            val state = Nav.pushOn(NavState(), Tab.NEWS, filing)
            val saved = with(NavSaver) { SaverScope { true }.save(state) }!!
            assertEquals(state, NavSaver.restore(saved))
        }
    }
}
