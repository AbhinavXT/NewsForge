package com.abhinavxt.newsforge.ui.scan

import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanHit
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.NotEnoughMemory
import com.abhinavxt.newsforge.data.ScanUniverse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class ScanFlowsTest {

    private fun rule(id: String, formula: String) = ScanRule(id, id, emptyList(), custom = true, formula = (Formula.parse(formula) as Formula.Parsed.Ok).query)
    private val a = rule("a", "close > 1")
    private val b = rule("b", "close > 2")
    private val scanned = Scanned(ScanUniverse.ALL, listOf(a, b), ScanResults(universe = 2, loaded = true, hits = mapOf("a" to emptyList<ScanHit>(), "b" to emptyList()), ran = setOf("a", "b")))

    @Test fun `an edited scan is being checked, the others keep their results`() {
        val shown = scanned.shown(ScanUniverse.ALL, listOf(rule("a", "close > 5"), b))
        assertEquals(setOf("b"), shown.ran)
        assertEquals(setOf("b"), shown.hits.keys)
    }

    @Test fun `a renamed scan keeps its results`() {
        assertEquals(setOf("a", "b"), scanned.shown(ScanUniverse.ALL, listOf(a.copy(name = "new"), b)).ran)
    }

    @Test fun `another list shows nothing of the old one`() {
        val shown = scanned.shown(ScanUniverse.NIFTY_50, listOf(a, b))
        assertEquals(emptySet<String>(), shown.ran)
        assertFalse(shown.loaded)
    }

    @Test fun `pages are asked only for the members of the list now chosen`() = runBlocking {
        val chosen = MutableStateFlow(ScanUniverse.ALL)
        val listed = MutableStateFlow(Listed(ScanUniverse.ALL, setOf("A", "B", "C")))
        val wanted = MutableStateFlow<Pair<ScanUniverse, Set<String>>?>(null)
        val job = launch { pagesWanted(chosen, listed).collect { wanted.value = it } }
        withTimeout(60_000) {
            wanted.first { it == ScanUniverse.ALL to emptySet<String>() }
            chosen.value = ScanUniverse.NIFTY_50
            assertEquals(emptySet<String>(), wanted.first { it?.first == ScanUniverse.NIFTY_50 }!!.second)
            listed.value = Listed(ScanUniverse.NIFTY_50, setOf("A"))
            wanted.first { it?.second == setOf("A") }
        }
        job.cancel()
    }

    @Test fun `two readers share one evaluation`() = runBlocking {
        val scope = CoroutineScope(Job() + Dispatchers.Default)
        val runs = AtomicInteger()
        val source = MutableStateFlow(1)
        val results = source.map { delay(20); it }.onEach { runs.incrementAndGet() }.oneForAll(scope, 0)
        withTimeout(60_000) {
            val both = List(2) { launch { results.first { it == 2 } } }
            results.first { it == 1 }
            source.value = 2
            both.forEach { it.join() }
        }
        assertEquals(2, runs.get())
        scope.cancel()
    }

    @Test fun `a track record that does not fit says so`() = runBlocking {
        val stocks = HeldStocks(setOf("A"), emptyMap(), list = ScanUniverse.ALL)
        val record = trackRecord(stocks, a) { throw NotEnoughMemory() }
        assertNull(record.backtest)
        assertEquals(NotEnoughMemory().message, record.problem)
        assertEquals("no room", trackRecord(stocks.copy(problem = "no room"), a) { error("not run") }.problem)
    }
}
