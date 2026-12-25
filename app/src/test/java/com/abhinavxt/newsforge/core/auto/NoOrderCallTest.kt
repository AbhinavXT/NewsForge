package com.abhinavxt.newsforge.core.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Zerodha access cannot trade: no source file may ask for an endpoint that places, changes or cancels an order. */
class NoOrderCallTest {
    private val sources = File("src/main/java").walk().filter { it.extension == "kt" || it.extension == "java" }.toList()

    /** Possessive, because the plain form recurses once per character and overflows the stack on long text. */
    private val literal = Regex("\"[^\"\\\\]*+(?:\\\\.[^\"\\\\]*+)*+\"")
    /** An order, trigger or basket path: "orders", "orders/regular", ".../gtt/triggers/1". */
    private val ordering = Regex("(^|/)(orders|gtt|baskets)($|[/?\$])")
    /** These only ask what an order would cost. */
    private val asksOnly = setOf("charges/orders", "margins/orders")

    @Test
    fun noSourceFileRequestsAnOrderEndpoint() {
        assertTrue("sources not found", sources.size > 100)
        val found = sources.flatMap { file ->
            literal.findAll(file.readText()).map { it.value.trim('"') }
                // A lone word is a path only in Zerodha's own files; elsewhere it is ordinary text.
                .filter { ' ' !in it && ('/' in it || "Kite" in file.name) }
                .filter { ordering.containsMatchIn(it) && it !in asksOnly }
                .map { "${file.name}: $it" }.toList()
        }
        assertEquals(emptyList<String>(), found)
    }

    /** Every request made of Zerodha, as written: a new or altered one fails until it is read and added here. */
    private val requests = setOf(
        "\"portfolio/holdings\"", "\"portfolio/positions\"", "\"mf/holdings\"", "\"mf/sips\"", "\"user/margins\"", "\"user/profile\"",
        "\"trades\"", "\"alerts\"", "\"alerts?uuid=\" + java.net.URLEncoder.encode(id, \"UTF-8\")",
        "\"charges/orders\"", "\"margins/orders\"", "path",
        "\"\$API/instruments/NFO\"", "\"\$API/instruments/NSE\"", "\"\$API/session/token\"", "\"\$API/\$path\"",
        "\"https://ws.kite.trade?api_key=\$apiKey&access_token=\${token()}\"",
    )
    private val paths = listOf("\"quote?\" + batch.joinToString", "\"instruments/historical/\$id/\$name?")

    /** The first argument of the call whose bracket opens just before [from]. */
    private fun argument(code: String, from: Int): String {
        var depth = 0
        var quoted = false
        var i = from
        while (i < code.length) {
            val c = code[i]
            if (quoted) {
                if (c == '\\') i++ else if (c == '"') quoted = false
            } else when (c) {
                '"' -> quoted = true
                '(', '{' -> depth++
                ')', '}' -> if (depth == 0) break else depth--
                ',' -> if (depth == 0) break
            }
            i++
        }
        return code.substring(from, i).trim()
    }

    /** What in KiteRepository's [code] asks Zerodha for something not on the list. */
    private fun unlisted(code: String): List<String> {
        val calls = Regex("(?<![.\\w])(?<!fun )(?:get|post|signed)\\(|\\.url\\(").findAll(code)
            // A property's getter is written "get()".
            .map { argument(code, it.range.last + 1) }.filter { it.isNotEmpty() && it !in requests }
        val built = Regex("\\bpath\\s*\\+?=\\s*(.*)").findAll(code).map { it.groupValues[1] }.filter { p -> paths.none(p::startsWith) }
        // The helpers that sign a request are for this file alone.
        val open = Regex("(?m)^[\\w \t]*fun (?:get|post|signed|send)\\(").findAll(code).map { it.value.trim() }.filterNot { it.startsWith("private ") }
        return (calls + built + open).toList()
    }

    private val kite get() = sources.single { it.name == "KiteRepository.kt" }.readText()

    @Test
    fun zerodhaIsAskedOnlyForWhatIsListed() {
        assertTrue(Regex("(?<![.\\w])(?<!fun )(?:get|post|signed)\\(").findAll(kite).count() > 10)
        assertEquals(emptyList<String>(), unlisted(kite))
    }

    @Test
    fun aJoinedOrBuiltOrderPathIsCaught() {
        for (planted in listOf(
            "send(Request.Builder().url(\"\$api/\" + WHERE + \"/regular\"))",
            "post(\"\$api/\" + WHERE + \"/regular\", body)",
            "post(\"/ord\" + \"ers/regular\", body)",
            "val path = \"/ord\" + \"ers/regular\"",
        )) {
            assertTrue(planted, unlisted("$kite\n    suspend fun plant() = $planted\n").isNotEmpty())
        }
    }

    /** The API's address and the access token are what an order would need, so no other file has them. */
    @Test
    fun onlyKiteRepositoryCanReachTheApi() {
        val needs = listOf("api.kite.trade", "ws.kite.trade", "access_token")
        assertEquals(emptyList<String>(), sources.filter { f -> f.name != "KiteRepository.kt" && needs.any { it in f.readText() } }.map { it.name })
    }
}
