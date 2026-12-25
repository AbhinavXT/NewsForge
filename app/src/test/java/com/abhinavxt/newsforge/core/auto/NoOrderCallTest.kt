package com.abhinavxt.newsforge.core.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Zerodha access cannot trade: no source file may ask for an endpoint that places, changes or cancels an order. */
class NoOrderCallTest {
    private val sources = File("src/main/java").walk().filter { it.extension == "kt" || it.extension == "java" }.toList()

    private val literal = Regex("\"(?:\\\\.|[^\"\\\\])*\"")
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

    /** Every request that writes anything to Zerodha is one of these. */
    @Test
    fun zerodhaIsOnlyWrittenToForLoginAlertsAndCosts() {
        val code = sources.single { it.name == "KiteRepository.kt" }.readLines()
        val writes = code.filter { Regex("\\.(post|put|delete|patch|method)\\(|(?<![.\\w])post\\(\"").containsMatchIn(it) && "fun post(" !in it }
        val allowed = listOf("\$API/session/token", "signed(\"alerts\")", "signed(\"alerts?uuid=", "post(\"charges/orders\"", "post(\"margins/orders\"")
        assertTrue(writes.isNotEmpty())
        assertEquals(emptyList<String>(), writes.filterNot { line -> allowed.any { it in line } })
    }
}
