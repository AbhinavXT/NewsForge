package com.abhinavxt.newsforge.core.assist

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiTest {
    private val tool = "stock_data" to "Reads stocks"

    // The shape Google's documentation shows for a call, then an answer.
    private val asks = """{"id":"x","status":"requires_action","steps":[{"type":"thought","signature":"abc=="},
        {"type":"function_call","id":"c1","name":"stock_data","arguments":{"symbols":["INFY","TCS"]}}]}"""
    private val answers = """{"status":"completed","steps":[{"type":"thought","signature":"d"},{"type":"model_output","content":[{"type":"text","text":"INFY is "},{"type":"text","text":"up."}]}]}"""

    @Test
    fun nothingIsStoredAndTheLastRoundMustAnswer() {
        val open = JSONObject(Gemini.request("m", "rules", listOf(Gemini.user("hi")), tool, mayCall = true))
        assertFalse(open.getBoolean("store"))
        assertEquals("rules", open.getString("system_instruction"))
        assertEquals("stock_data", open.getJSONArray("tools").getJSONObject(0).getString("name"))
        assertFalse(open.has("generation_config"))
        val last = JSONObject(Gemini.request("m", "rules", listOf(Gemini.user("hi")), tool, mayCall = false))
        assertEquals("none", last.getJSONObject("generation_config").getString("tool_choice"))
        assertFalse(JSONObject(Gemini.request("m", "r", listOf(Gemini.user("hi")), null, true)).has("tools"))
    }

    @Test
    fun aLookupGoesBackWithEverythingTheModelProduced() {
        val reply = Gemini.parse(asks)
        assertEquals(listOf(Gemini.Call("c1", "stock_data", listOf("INFY", "TCS"))), reply.calls)
        assertEquals("", reply.text)
        // Without its own signed thought the next request is refused.
        assertEquals("abc==", reply.steps.getJSONObject(0).getString("signature"))
        val result = Gemini.result(reply.calls.single(), "INFY 1500", failed = false)
        assertEquals("c1", result.getString("call_id"))
        assertEquals("INFY 1500", result.getJSONArray("result").getJSONObject(0).getString("text"))
    }

    @Test
    fun theAnswerIsTheTextOnly() {
        assertEquals("INFY is up.", Gemini.parse(answers).text)
        assertEquals("", Gemini.parse("{}").text)
    }

    @Test
    fun refusalsSayWhatToDo() {
        assertTrue("rejected" in Gemini.problem(400, """{"error":{"code":400,"message":"API key not valid. Please pass a valid API key."}}"""))
        // As the service really answers a wrong key.
        assertTrue("rejected" in Gemini.problem(400, """[{"error":{"code":400,"message":"API key not valid. Please pass a valid API key.","status":"INVALID_ARGUMENT"}}]"""))
        assertTrue("free limit" in Gemini.problem(429, "{}"))
        assertTrue("busy" in Gemini.problem(503, "<html>"))
        assertEquals("The request failed (404).", Gemini.problem(404, ""))
    }

    @Test
    fun withheldHoldingsAreSaidToBeWithheld() {
        val text = AskContext.render(AskContext.Snapshot(nowMillis = 0, holdingsWithheld = true))
        assertTrue("Not shared with you" in text)
        assertTrue(AskContext.WITHOUT_HOLDINGS.isNotEmpty() && AskContext.WITHOUT_HOLDINGS.none { "my holdings" in it })
    }

    @Test
    fun aPdfGoesBeforeTheQuestionInItsOwnStep() {
        // Text that reads like the file's place must not be taken for it.
        val rules = "\"data\":\"__nf_pdf_data__\""
        val body = Gemini.request("m", rules, listOf(Gemini.userWithPdf("What is this?")), tool = null, mayCall = false)
        val (before, after) = Gemini.aroundFile(body)
        val sent = JSONObject(before + "QUJD" + after)
        assertEquals(rules, sent.getString("system_instruction"))
        val step = sent.getJSONArray("input").getJSONObject(0)
        assertEquals("user_input", step.getString("type"))
        val content = step.getJSONArray("content")
        assertEquals("document", content.getJSONObject(0).getString("type"))
        assertEquals("application/pdf", content.getJSONObject(0).getString("mime_type"))
        assertEquals("QUJD", content.getJSONObject(0).getString("data"))
        assertEquals("What is this?", content.getJSONObject(1).getString("text"))
        assertFalse(sent.getBoolean("store"))
    }
}
