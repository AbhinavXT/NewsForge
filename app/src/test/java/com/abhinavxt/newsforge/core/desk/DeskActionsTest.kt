package com.abhinavxt.newsforge.core.desk

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeskActionsTest {

    private fun row(id: String, body: String = "", title: String? = null, symbols: List<String> = emptyList(), chart: String? = null) =
        DeskMessage(id, "Price", title, body, 0L, symbols, chart)

    private val stockActions = listOf(DeskAction.Chart("BEL"), DeskAction.SetAlert("BEL"), DeskAction.PaperTrade("BEL"))

    @Test
    fun `a notice about one stock offers its chart, an alert and a paper trade`() {
        assertEquals(stockActions, DeskActions.of(row("app:price#1", symbols = listOf("BEL", "BEL"))))
    }

    @Test
    fun `no stock or several offer nothing`() {
        assertEquals(emptyList<DeskAction>(), DeskActions.of(row("app:scan#1")))
        assertEquals(emptyList<DeskAction>(), DeskActions.of(row("app:scan#1", symbols = listOf("BEL", "HAL"))))
        assertEquals(emptyList<DeskAction>(), DeskActions.of(row("app:scan#1", symbols = listOf("HAL"), chart = "BEL")))
    }

    @Test
    fun `a row with its own chart button does not offer the chart twice`() {
        val answer = row(answerId("1"), title = "chart BEL", symbols = listOf("BEL"), chart = "BEL")
        assertEquals(stockActions.drop(1) + DeskAction.Again("chart BEL", true), DeskActions.of(answer))
    }

    @Test
    fun `a typed line and its answer can be run again`() {
        val again = listOf(DeskAction.Again("price BEL", true))
        assertEquals(again, DeskActions.of(row(questionId("1"), body = "price BEL")))
        assertEquals(again, DeskActions.of(row(answerId("1"), body = "410", title = "price BEL")))
    }

    @Test
    fun `a line that edits, is refused or does not parse only fills the field`() {
        for (line in listOf("follow BEL", "alert BEL > 410", "buy BEL", "prise BEL")) {
            assertEquals(listOf(DeskAction.Again(line, false)), DeskActions.of(row(questionId("1"), body = line)))
        }
    }

    @Test
    fun `a due reminder has a run button and nothing in the menu`() {
        val note = DeskMessage("app:scheduled#s#1", "Scheduled", "portfolio", "Due at 15:40.", 0L, emptyList(), null)
        assertEquals("portfolio", DeskActions.reminder(note))
        assertEquals(emptyList<DeskAction>(), DeskActions.of(note))
    }

    @Test
    fun `a note that a scheduled run was skipped can be run again`() {
        val note = DeskMessage("app:scheduled#s#1", "Scheduled", "preopen", "Not run.", 0L, emptyList(), null)
        assertNull(DeskActions.reminder(note))
        assertEquals(listOf(DeskAction.Again("preopen", true)), DeskActions.of(note))
    }

    @Test
    fun `the line a scheduled run filed is run again like a typed one`() {
        val asked = DeskMessage(questionId("1"), "Scheduled", null, "preopen", 0L, emptyList(), null)
        assertNull(DeskActions.reminder(asked))
        assertEquals(listOf(DeskAction.Again("preopen", true)), DeskActions.of(asked))
    }
}
