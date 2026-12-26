@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)

package com.abhinavxt.newsforge.ui.scan

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.data.NotEnoughMemory
import com.abhinavxt.newsforge.data.PriceEvents
import com.abhinavxt.newsforge.data.SessionBars
import com.abhinavxt.newsforge.data.over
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
    symbols: Flow<Set<String>>,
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

    val stocks: SharedFlow<HeldStocks> = symbols
        // The files are read once per change of the list or the files, not with every change of the stored bars.
        .flatMapLatest { names -> version.conflate().map { names to read(names) } }
        .flatMapLatest { (names, read) ->
            val inFiles = read.getOrElse { return@flatMapLatest flowOf(HeldStocks(names, emptyMap(), it.message)) }
            stored(names).distinctUntilChanged().map { HeldStocks(names, inFiles?.over(names, it, events(), clock()) ?: it) }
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
    combine(with, map { it.symbols }.distinctUntilChanged()) { a, names -> a to names }.flatMapLatest { (a, names) ->
        combine(filter { it.symbols == names }, pages) { stocks, _ -> stocks }.conflate().map { run(it, a) }
    }

/**
 * Begins with what it last gave, or with [first]: the page shows the chosen list and the state of its
 * prices while the first scan, some seconds for the whole market, is still running.
 */
fun <T> Flow<T>.fromLast(first: T): Flow<T> {
    val last = AtomicReference(first)
    return onEach(last::set).onStart { emit(last.get()) }
}
