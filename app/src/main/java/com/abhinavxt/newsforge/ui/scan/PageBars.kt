@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)

package com.abhinavxt.newsforge.ui.scan

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.scan.Backtest
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.NotEnoughMemory
import com.abhinavxt.newsforge.data.PriceEvents
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.data.SessionBars
import com.abhinavxt.newsforge.data.over
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicReference

/** The bars the Scans page draws from, kept only while it is watched. */
class PageBars(
    scope: CoroutineScope,
    listed: Flow<Listed>,
    /** Goes up as daily files arrive. */
    version: Flow<Int>,
    /** The daily files' bars; null without them. */
    private val files: suspend (Set<String>) -> SessionBars?,
    stored: (Set<String>) -> Flow<Map<String, List<Candle>>>,
    events: suspend () -> PriceEvents?,
    clock: () -> Long,
    keepMillis: Long = 5_000,
) {
    /** What the page last drew from, for the preview to count over. */
    @Volatile var held: HeldStocks? = null
        private set

    /** Goes up with each new [held]; the bars themselves would be kept, or compared, by whoever watched them. */
    val drawn = MutableStateFlow(0)

    val stocks: SharedFlow<HeldStocks> = listed
        // The files are read once per change of the list or the files, not with every change of the stored bars.
        .flatMapLatest { of -> version.conflate().map { of to read(of.symbols) } }
        .flatMapLatest { (of, read) ->
            val (list, names, named) = of
            val inFiles = read.getOrElse { return@flatMapLatest flowOf(HeldStocks(names, emptyMap(), it.message, list, named)) }
            stored(names).distinctUntilChanged().map { HeldStocks(names, inFiles?.over(names, it, events(), clock()) ?: it, list = list, named = named) }
        }
        .debounce(300)
        .onEach { held = it; drawn.update { n -> n + 1 } }
        .onCompletion { held = null }
        .flowOn(Dispatchers.Default)
        // Only the newest waits for a slow reader: each may hold the bars of the whole market.
        .conflate()
        .shareIn(scope, SharingStarted.WhileSubscribed(keepMillis, replayExpirationMillis = 0), replay = 1)

    private suspend fun read(names: Set<String>): Result<SessionBars?> = try {
        Result.success(files(names))
    } catch (e: NotEnoughMemory) {
        Result.failure(e)
    }
}

/**
 * Runs [run] over the newest stocks. Other [with] or another list starts it afresh; a change of the bars
 * or of [pages] lets a run finish, and then it runs once more over the newest, however many changes came.
 */
fun <A, T> Flow<HeldStocks>.scanned(with: Flow<A>, pages: Flow<Int>, run: suspend (HeldStocks, A) -> T): Flow<T> =
    combine(with, map { Listed(it.list ?: ScanUniverse.FOLLOWED, it.symbols, it.named) }.distinctUntilChanged()) { a, of -> a to of }.flatMapLatest { (a, of) ->
        combine(filter { Listed(it.list ?: ScanUniverse.FOLLOWED, it.symbols, it.named) == of }, pages) { stocks, _ -> stocks }.conflate().map { run(it, a) }
    }

/**
 * Begins with what it last gave, or with [first]: the page shows the chosen list and the state of its
 * prices while the first scan, some seconds for the whole market, is still running.
 */
fun <T> Flow<T>.fromLast(first: T): Flow<T> {
    val last = AtomicReference(first)
    return onEach(last::set).onStart { emit(last.get()) }
}

/** The stocks of [list]. */
data class Listed(val list: ScanUniverse, val symbols: Set<String>, val named: String? = null)

/**
 * Loads the first bars of an own list's stocks, which no background sync does. Collect only while the
 * page is shown: cancelling it stops the loading, and [warm] stops with it.
 */
suspend fun warmOwnList(listed: Flow<Listed>, warm: suspend (List<String>) -> Unit) = listed.collectLatest {
    if (it.named != null) runCatching { warm(it.symbols.toList()) }.onFailure { e -> if (e is CancellationException) throw e }
}

/** The companies whose pages may be fetched: none for an own list, whose scan reads only saved pages, none for the whole market, nor while the chosen list's members are unknown. */
fun pagesWanted(chosen: Flow<ScanUniverse>, listed: Flow<Listed>): Flow<Pair<ScanUniverse, Set<String>>> =
    combine(chosen, listed) { u, l -> u to if (l.named == null && l.list == u && u != ScanUniverse.ALL) l.symbols else emptySet() }.distinctUntilChanged()

/** What a run over [list] under [rules] found. */
data class Scanned(val list: ScanUniverse?, val rules: List<ScanRule>, val results: ScanResults, val named: String? = null) {
    /** Without what was found on another list, or under conditions since changed: that is being checked again. */
    fun shown(list: ScanUniverse, rules: List<ScanRule>, named: String? = null): ScanResults {
        if (list != this.list || named != this.named) return ScanResults()
        val now = rules.associateBy { it.id }
        val same = this.rules.filter { now[it.id]?.copy(name = it.name) == it }.mapTo(HashSet()) { it.id }
        return results.copy(hits = results.hits.filterKeys { it in same }, ran = results.ran.filterTo(HashSet()) { it in same })
    }
}

fun <T> Flow<T>.oneForAll(scope: CoroutineScope, first: T): Flow<T> = fromLast(first).shareIn(scope, SharingStarted.WhileSubscribed(), replay = 1)

/** The selected rule's past signals on [list]; [problem] says why they could not be worked out. */
data class TrackRecord(val list: ScanUniverse?, val rule: ScanRule, val backtest: Backtest?, val problem: String? = null, val named: String? = null)

suspend fun trackRecord(stocks: HeldStocks, rule: ScanRule, run: suspend () -> Backtest): TrackRecord {
    stocks.problem?.let { return TrackRecord(stocks.list, rule, null, it, stocks.named) }
    return try {
        TrackRecord(stocks.list, rule, run(), named = stocks.named)
    } catch (e: NotEnoughMemory) {
        TrackRecord(stocks.list, rule, null, e.message, stocks.named)
    }
}
