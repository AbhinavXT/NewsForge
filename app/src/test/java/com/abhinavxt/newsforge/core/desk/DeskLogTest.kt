package com.abhinavxt.newsforge.core.desk

import org.junit.Assert.assertEquals
import org.junit.Test

class DeskLogTest {

    private fun message(id: String) = DeskMessage(id, "You", null, "", 0L)

    @Test
    fun `a question with no answer and no job is unanswered`() {
        val messages = listOf(
            message(questionId("1")), message(answerId("1")), message(questionId("2")),
            message(questionId("3")), message("app:price#4"),
        )
        assertEquals(setOf("2"), unanswered(messages, running = setOf("3")))
    }

    @Test
    fun `a change asks to be checked before sending again`() {
        assertEquals("The app closed before this finished. Send it again.", closedBeforeAnswer("price BEL"))
        assertEquals(
            "The app closed before this finished. Check `alerts`, `journal`, `paper` or `watchlist` before sending it again.",
            closedBeforeAnswer("follow BEL"),
        )
    }

    @Test
    fun `the view draws a private answer and notes only a question from an earlier run`() {
        val messages = listOf(
            message(questionId("1")).copy(body = "follow BEL"),
            message(questionId("20")).copy(body = "price BEL"),
            message(answerId("30")).copy(body = "not kept"),
        )
        val view = deskView(messages, emptySet(), mapOf("30" to DeskAnswer("Value 12 lakh", listOf("BEL"), "BEL")), startedAt = 10)
        assertEquals(setOf(questionId("1")), view.lost.keys)
        assertEquals(closedBeforeAnswer("follow BEL"), view.lost.getValue(questionId("1")))
        assertEquals("Value 12 lakh", view.messages.last().body)
        assertEquals(listOf("BEL"), view.messages.last().symbols)
        assertEquals("BEL", view.messages.last().chart)
    }

    @Test
    fun `a scheduled line the app was killed on says so`() {
        val question = DeskMessage(questionId("5"), DeskTag.SCHEDULED.label, null, "market", 5)
        val view = deskView(listOf(question), emptySet(), emptyMap(), startedAt = 10)
        assertEquals("The app closed before this finished. Send it again.", view.lost[question.id])
    }
}
