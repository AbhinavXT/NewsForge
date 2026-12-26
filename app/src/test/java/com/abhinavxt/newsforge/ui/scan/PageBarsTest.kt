package com.abhinavxt.newsforge.ui.scan

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.data.NotEnoughMemory
import com.abhinavxt.newsforge.data.ScanUniverse
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class PageBarsTest {

    private val scope = CoroutineScope(Job() + Dispatchers.Default)

    @After fun stop() = scope.cancel()

    private fun bars(close: Int) = mapOf("A" to listOf(Candle(1, 1.0, 1.0, 1.0, close.toDouble(), 1.0)))
    private fun stocks(close: Int, vararg names: String = arrayOf("A")) = HeldStocks(names.toSet(), bars(close))
    private val HeldStocks.close get() = bars.getValue("A").single().close.toInt()

    @Test fun `changed bars let a scan finish, which then runs once more on the newest`() = runBlocking {
        val source = MutableStateFlow(stocks(0))
        val started = CopyOnWriteArrayList<Int>()
        val finished = CopyOnWriteArrayList<Int>()
        val gate = CompletableDeferred<Unit>()
        val job = scope.launch {
            source.scanned(MutableStateFlow("rule"), MutableStateFlow(0)) { stocks, _ -> started += stocks.close; gate.await(); finished += stocks.close }.collect {}
        }
        withTimeout(60_000) {
            while (started.isEmpty()) delay(5)
            for (i in 1..20) { source.value = stocks(i); delay(5) }
            gate.complete(Unit)
            while (20 !in finished) delay(5)
        }
        job.cancelAndJoin()
        assertEquals("the first was cancelled", 0, finished.first())
        assertEquals("every one that started finished", started.toList(), finished.toList())
    }

    @Test fun `another rule or another list starts it afresh at once`() = runBlocking {
        val source = MutableStateFlow(stocks(0))
        val rule = MutableStateFlow("slow")
        val seen = MutableStateFlow("")
        scope.launch {
            source.scanned(rule, MutableStateFlow(0)) { stocks, with ->
                seen.value = "$with ${stocks.symbols.size}"
                if (with == "slow" || stocks.symbols.size == 1) awaitCancellation()
            }.collect {}
        }
        withTimeout(60_000) {
            seen.first { it == "slow 1" }
            rule.value = "quick"
            seen.first { it == "quick 1" }
            source.value = stocks(1, "A", "B")
            seen.first { it == "quick 2" }
        }
        Unit
    }

    @Test fun `the bars are let go once nobody watches, and read again for the next`() = runBlocking {
        var reads = 0
        val page = PageBars(scope, MutableStateFlow(Listed(ScanUniverse.ALL, setOf("A"))), MutableStateFlow(0), { reads++; null }, { MutableStateFlow(bars(1)) }, { null }, { 0 }, keepMillis = 0)
        withTimeout(60_000) {
            val watching = scope.launch { page.stocks.collect {} }
            assertEquals(1, page.stocks.first().close)
            while (page.held == null) delay(5)
            watching.cancelAndJoin()
            while (page.held != null || page.stocks.replayCache.isNotEmpty()) delay(5)
            page.stocks.first()
        }
        assertEquals(2, reads)
    }

    @Test fun `new daily files are read, and too many stocks end in a message`() = runBlocking {
        val version = MutableStateFlow(0)
        val page = PageBars(scope, MutableStateFlow(Listed(ScanUniverse.ALL, setOf("A"))), version, { if (version.value > 0) throw NotEnoughMemory() else null }, { MutableStateFlow(bars(1)) }, { null }, { 0 })
        val watching = scope.launch { page.stocks.collect {} }
        withTimeout(60_000) {
            assertNull(page.stocks.first().problem)
            version.value = 1
            assertEquals(NotEnoughMemory().message, page.stocks.first { it.problem != null }.problem)
        }
        watching.cancelAndJoin()
    }

    @Test fun `the page is drawn before its first scan ends, and later with the last one meanwhile`() = runBlocking {
        val scan = CompletableDeferred<Int>()
        val results = kotlinx.coroutines.flow.flow { emit(scan.await()) }.fromLast(0)
        assertEquals(0, withTimeout(10_000) { results.first() })
        scan.complete(7)
        withTimeout(10_000) { results.first { it == 7 } }
        assertEquals(7, results.first())
    }
}
