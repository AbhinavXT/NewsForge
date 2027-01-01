package com.abhinavxt.newsforge.ui.nav

import androidx.compose.runtime.saveable.SaverScope
import com.abhinavxt.newsforge.ui.NavSaver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AskEntryTest {

    @Test
    fun aStocksPagesAreAboutThatStock() {
        listOf(
            Detail.Symbol("INFY"), Detail.Chart("INFY"), Detail.Accounts("INFY"), Detail.Documents("INFY"),
            Detail.Note("INFY"), Detail.Peers("INFY"), Detail.Web("INFY"), Detail.StrategyLab("INFY"), Detail.Options("INFY"),
        ).forEach { assertEquals(it.toString(), AskTarget.Page("INFY"), askTarget(it)) }
    }

    @Test
    fun otherPagesAreAboutNoStock() {
        listOf(
            null, Detail.Settings, Detail.Tools, Detail.Web(), Detail.StrategyLab(), Detail.Options(), Detail.Options("BANKNIFTY"),
            Detail.Compare(listOf("INFY", "TCS")), Detail.Paper("INFY"),
        ).forEach { assertEquals(it.toString(), AskTarget.Page(null), askTarget(it)) }
    }

    @Test
    fun aStockPickedOnTheScreenWins() {
        assertEquals("TCS", subjectSymbol(Detail.StrategyLab("INFY"), shown = "TCS"))
        assertEquals("TCS", subjectSymbol(Detail.Options(), shown = "TCS"))
        assertNull(subjectSymbol(Detail.Options("INFY"), shown = "NIFTY"))
        assertNull("half typed, or many stocks", subjectSymbol(Detail.StrategyLab("INFY"), shown = ""))
        assertEquals("INFY", subjectSymbol(Detail.Symbol("INFY"), shown = "TCS"))
    }

    @Test
    fun aLoadedArticleOpensItsSheetAndOtherwiseThePage() {
        val page = Detail.Reader("https://example.com/a")
        assertEquals(AskTarget.Article(page.url), askTarget(page, articleReady = true))
        assertEquals(AskTarget.Page(null), askTarget(page, articleReady = false))
    }

    @Test
    fun onTheAskPageItDoesNothing() {
        assertEquals(AskTarget.Nothing, askTarget(Detail.Ask()))
        assertEquals(AskTarget.Nothing, askTarget(Detail.Ask("INFY")))
    }

    @Test
    fun theStockAskedAboutSurvivesSaveAndRestore() {
        val state = NavState(Tab.NEWS, mapOf(Tab.NEWS to listOf(Detail.Symbol("M&M"), Detail.Ask("M&M")), Tab.HOME to listOf(Detail.Ask())))
        val saved = with(NavSaver) { SaverScope { true }.save(state) }!!
        assertEquals(state, NavSaver.restore(saved))
    }

    @Test
    fun anAskSavedBeforeItHadAStockRestores() {
        val restored = NavSaver.restore(arrayListOf("NEWS", "NEWS:ASK:"))!!
        assertEquals(Detail.Ask(), restored.current)
    }

    @Test
    fun askingFromTheFeedKeepsItsSearch() {
        assertTrue(keepsFeedSearch(Nav.push(NavState(tab = Tab.NEWS), Detail.Ask())))
    }

    @Test
    fun aShownPdfOpensItsSheetAndOtherwiseThePageAboutItsStock() {
        val page = Detail.Filing("https://example.com/a.pdf", "Outcome", "INFY")
        assertEquals(AskTarget.Document(page.url), askTarget(page, articleReady = true))
        assertEquals(AskTarget.Page("INFY"), askTarget(page, articleReady = false))
    }

    @Test
    fun theSheetStaysForThePageItWasOpenedOnAndGoesWhenThatIsLeft() {
        val url = "https://example.com/a.pdf"
        assertEquals(url, askingOn(Detail.Reader(url), url))
        assertEquals(url, askingOn(Detail.Filing(url, "Outcome", "INFY"), url))
        assertNull(askingOn(Detail.Filing("https://example.com/b.pdf"), url))
        assertNull(askingOn(Detail.Reader("https://example.com/b"), url))
        assertNull(askingOn(Detail.Ask(), url))
        assertNull(askingOn(null, url))
        assertNull(askingOn(Detail.Ask(), null))
    }
}
