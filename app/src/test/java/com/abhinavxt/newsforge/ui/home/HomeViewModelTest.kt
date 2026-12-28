package com.abhinavxt.newsforge.ui.home

import androidx.lifecycle.SavedStateHandle
import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.home.HomeLayout
import com.abhinavxt.newsforge.core.home.HomeList
import com.abhinavxt.newsforge.core.home.HomeUniverse
import com.abhinavxt.newsforge.core.kite.KiteQuote
import com.abhinavxt.newsforge.core.lists.NamedList
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.research.Holding
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.FakePreferences
import com.abhinavxt.newsforge.data.Headline
import com.abhinavxt.newsforge.data.HomePreferences
import com.abhinavxt.newsforge.data.HomeRepository
import com.abhinavxt.newsforge.data.HomeSources
import com.abhinavxt.newsforge.data.IpoBoardResult
import com.abhinavxt.newsforge.data.KiteAccount
import com.abhinavxt.newsforge.data.SessionBars
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class HomeViewModelTest {

    private class Fake : HomeSources {
        override val signedIn = MutableStateFlow(false)
        override fun checkLogin() = signedIn.value
        override val account = MutableStateFlow<KiteAccount?>(null)
        var problem: String? = null
        override suspend fun readAccount(): String? = problem
        override suspend fun kiteQuotes(keys: List<String>, into: MutableMap<String, KiteQuote>): String? = null
        override val headline = MutableStateFlow(Headline())
        override suspend fun refreshIndices() {}
        override val rows = MutableStateFlow<Map<String, DeskPayload>>(emptyMap())
        override val quotes = MutableStateFlow<Map<String, DeskPayload>>(emptyMap())
        override suspend fun refreshRows() {}
        override suspend fun refreshQuotes(symbols: List<String>) {}
        override suspend fun members(index: String) = emptyList<String>()
        override val followed: Flow<List<String>> = flowOf(emptyList())
        override val named: Flow<List<NamedList>> = flowOf(emptyList())
        override val holdings = MutableStateFlow<List<Holding>>(emptyList())
        override val paper: Flow<List<PaperTrade>> = flowOf(emptyList())
        override val sessionVersion = MutableStateFlow(0)
        override suspend fun sessionBars(count: Int, symbols: Set<String>) = SessionBars(emptyList(), emptyMap())
        override suspend fun storedBars(symbols: List<String>) = emptyMap<String, List<com.abhinavxt.newsforge.core.quote.Candle>>()
        override suspend fun priceEvents() = null
        override val pagesWritten = MutableStateFlow(0)
        override suspend fun savedFigures(rules: List<ScanRule>, symbols: Set<String>) = emptyMap<String, Map<Formula.Fact, Double>>()
        override fun cachedIpos(): IpoBoardResult? = null
        override suspend fun ipos(): IpoBoardResult? = null
        /** The first read of the events works, then breaks when told; the next waits to be mended. */
        val breaks = CompletableDeferred<Unit>()
        val mends = CompletableDeferred<Unit>()
        private var reads = 0
        override val events: Flow<List<UpcomingEvent>> = flow {
            if (reads++ == 0) {
                emit(listOf(results("A")))
                breaks.await()
                throw java.io.IOException("no")
            }
            mends.await()
            emit(listOf(results("A"), results("B")))
        }

        private fun results(symbol: String) = UpcomingEvent(symbol, symbol, EventType.RESULTS, "Results", 0L, "test")
    }

    private val fake = Fake()
    private val scope = CoroutineScope(Job() + Dispatchers.Default)
    private val stored = FakePreferences()
    private val preferences = HomePreferences({ stored }, Dispatchers.Default)
    private val saved = SavedStateHandle()

    private fun model() = HomeViewModel(HomeRepository(fake, preferences.layout, compute = Dispatchers.Default, tickMillis = 20), preferences, flowOf(emptyList()), saved, scope)

    @After fun stop() = scope.cancel()

    private fun <T> await(flow: Flow<T>, wanted: (T) -> Boolean): T = runBlocking { withTimeout(5_000) { flow.first(wanted) } }

    @Test fun `the first shown list is selected, a choice is kept, and a switched off one gives way`() {
        val model = model()
        val all = HomeList.entries
        assertEquals(all[0], await(model.selectedList) { it != null })
        model.selectList(all[2])
        assertEquals(all[2], await(model.selectedList) { it == all[2] })
        // Another model over the same saved state, as after the process was recreated.
        assertEquals(all[2], await(model().selectedList) { it != null })
        model.update { it.copy(lists = HomeLayout.show(it.lists, all[2].id, false)) }
        assertEquals(all[0], await(model.selectedList) { it != all[2] })
    }

    @Test fun `the list state follows the selected tab`() {
        val model = model()
        val job = scope.launch { model.list.collect { } }
        await(model.list) { it?.list == HomeList.entries[0] }
        model.selectList(HomeList.BEARISH)
        await(model.list) { it?.list == HomeList.BEARISH }
        job.cancel()
    }

    @Test fun `changes are saved and reset puts back the default`() {
        val model = model()
        await(model.layout) { it != null }
        model.update { it.copy(chartSymbol = "INFY") }
        assertEquals("INFY", await(preferences.layout) { it.chartSymbol == "INFY" }.chartSymbol)
        model.reset()
        assertEquals(HomeLayout.DEFAULT_CHART, await(model.layout) { it?.chartSymbol != "INFY" }!!.chartSymbol)
    }

    @Test fun `a save then a reset at once ends at the default, in the screen's copy and on disk`() {
        val model = model()
        await(model.layout) { it != null }
        val start = HomeLayout.default(HomePreferences.LIST_IDS)
        repeat(50) {
            model.update { it.copy(sections = HomeLayout.show(it.sections, "account", false)) }
            model.update { it.copy(universe = HomeUniverse.Index("NIFTY 100")) }
            // Both changes hold: the second did not start from an older copy.
            assertEquals(false, model.layout.value!!.sections.first { s -> s.id == "account" }.visible)
            assertEquals(HomeUniverse.Index("NIFTY 100"), model.layout.value!!.universe)
            model.reset()
            assertEquals(start, model.layout.value)
        }
        runBlocking { delay(100) }
        assertEquals(start, model.layout.value)
        await(HomePreferences({ stored }, Dispatchers.Default).layout) { it == start }
    }

    @Test fun `a part that fails says so, keeps what it showed and is tried again`() {
        val model = model()
        val job = scope.launch { model.earnings.collect { } }
        fun symbols() = model.earnings.value.value?.map { it.symbol }
        await(model.earnings) { it.value != null && !it.failed }
        fake.breaks.complete(Unit)
        await(model.earnings) { it.failed }
        assertEquals(listOf("A"), symbols())
        fake.mends.complete(Unit)
        await(model.earnings) { !it.failed && it.value?.size == 2 }
        job.cancel()
    }

    @Test fun `a refresh that fails says why, and one that works says nothing`() {
        fake.signedIn.value = true
        fake.problem = "Zerodha did not answer"
        val model = model()
        model.refresh()
        assertEquals("Zerodha did not answer", await(model.message) { it != null }!!.text)
        fake.problem = null
        val other = model()
        other.refresh()
        val said = await(other.message) { it != null }!!
        assertEquals("Updated", said.text)
        assertFalse(said.error)
    }
}
