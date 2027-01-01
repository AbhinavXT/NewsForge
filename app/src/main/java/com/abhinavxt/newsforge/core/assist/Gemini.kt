package com.abhinavxt.newsforge.core.assist

import org.json.JSONArray
import org.json.JSONObject

/** Google's Interactions API as text in and out: what a request says, and what an answer or error means. */
object Gemini {
    const val URL = "https://generativelanguage.googleapis.com/v1beta/interactions"

    /** A question the model asks of the app before it answers. */
    data class Call(val id: String, val name: String, val symbols: List<String>)

    /** @property steps everything the model produced, which has to go back unchanged with the results of its [calls]. */
    data class Reply(val steps: JSONArray, val text: String, val calls: List<Call>)

    fun user(text: String): JSONObject = JSONObject().put("type", "user_input").put("content", text)

    /** Stands in a request for a file's base64, which is written only as the request is sent. */
    private const val FILE = "__nf_pdf_data__"

    /** A question with a PDF before it. The file itself is not here: see [aroundFile]. */
    fun userWithPdf(text: String): JSONObject = JSONObject().put("type", "user_input").put(
        "content",
        JSONArray()
            .put(JSONObject().put("type", "document").put("data", FILE).put("mime_type", "application/pdf"))
            .put(JSONObject().put("type", "text").put("text", text)),
    )

    /** [body], which holds one [userWithPdf], as what goes before the file's base64 and what goes after it. */
    fun aroundFile(body: String): Pair<String, String> {
        // Quotes inside any text are escaped, so only the field itself can read like this.
        val field = "\"data\":\"$FILE\""
        val at = body.indexOf(field)
        require(at >= 0) { "No file in the request" }
        val start = at + field.length - FILE.length - 1
        return body.substring(0, start) to body.substring(start + FILE.length)
    }

    fun model(text: String): JSONObject =
        JSONObject().put("type", "model_output").put("content", JSONArray().put(JSONObject().put("type", "text").put("text", text)))

    fun result(call: Call, text: String, failed: Boolean): JSONObject =
        JSONObject().put("type", "function_result").put("name", call.name).put("call_id", call.id)
            .put("is_error", failed)
            .put("result", JSONArray().put(JSONObject().put("type", "text").put("text", text)))

    /** @param tool the one function on offer, as name and description; it takes a list of symbols. */
    fun request(model: String, instructions: String, steps: List<JSONObject>, tool: Pair<String, String>?, mayCall: Boolean): String =
        JSONObject()
            .put("model", model)
            // Otherwise Google keeps every request, answers included, for later follow-ups.
            .put("store", false)
            .put("system_instruction", instructions)
            .put("input", JSONArray(steps))
            .apply {
                if (tool == null) return@apply
                val symbols = JSONObject().put("type", "array").put("items", JSONObject().put("type", "string"))
                    .put("description", "NSE symbols, such as INFY or M&M")
                put(
                    "tools",
                    JSONArray().put(
                        JSONObject().put("type", "function").put("name", tool.first).put("description", tool.second).put(
                            "parameters",
                            JSONObject().put("type", "object").put("properties", JSONObject().put("symbols", symbols)).put("required", JSONArray().put("symbols")),
                        ),
                    ),
                )
                if (!mayCall) put("generation_config", JSONObject().put("tool_choice", "none"))
            }
            .toString()

    /** Google sends its refusals as a list of one, which its documentation does not say. */
    private fun read(body: String): JSONObject = if (body.trimStart().startsWith("[")) JSONArray(body).getJSONObject(0) else JSONObject(body)

    fun parse(body: String): Reply {
        val steps = read(body).optJSONArray("steps") ?: JSONArray()
        val all = (0 until steps.length()).mapNotNull { steps.optJSONObject(it) }
        val text = all.filter { it.optString("type") == "model_output" }.flatMap { step ->
            val content = step.optJSONArray("content") ?: JSONArray()
            (0 until content.length()).mapNotNull { content.optJSONObject(it) }.filter { it.optString("type") == "text" }.map { it.optString("text") }
        }
        val calls = all.filter { it.optString("type") == "function_call" }.map { step ->
            val asked = step.optJSONObject("arguments")?.optJSONArray("symbols") ?: JSONArray()
            Call(step.optString("id"), step.optString("name"), (0 until asked.length()).map { asked.optString(it) })
        }
        return Reply(steps, text.joinToString("").trim(), calls)
    }

    /** What to tell the reader about a refusal, by its status and body. */
    fun problem(status: Int, body: String): String {
        val said = runCatching { read(body).getJSONObject("error").getString("message") }.getOrNull()
        return when {
            status == 401 || said?.contains("API key", ignoreCase = true) == true -> "Google rejected the API key. Check it in Ask NewsForge."
            status == 403 -> "This key isn't allowed to make the call. Check its project in Google AI Studio."
            status == 429 -> "Gemini's free limit is used up for now. Wait a minute and try again. If it still says this, today's questions are gone: " +
                "they come back in the early afternoon, India time. The other Gemini model has its own limit."
            status >= 500 -> "Gemini is busy. Try again shortly."
            else -> (said ?: "The request failed ($status).").take(240)
        }
    }
}
