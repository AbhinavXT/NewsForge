@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.abhinavxt.newsforge.ui.scan

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.LeftOut
import com.abhinavxt.newsforge.core.scan.Loading
import com.abhinavxt.newsforge.core.scan.PriceLoad
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.FactsRepository
import com.abhinavxt.newsforge.data.NotEnoughMemory
import com.abhinavxt.newsforge.data.PriceEvents
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.data.evaluateScans
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest

/** The stocks scanned and the daily bars the phone has for them. */
data class HeldStocks(
    val symbols: Set<String>,
    val bars: Map<String, List<Candle>>,
    /** Why there are no bars, when they could not be read. */
    val problem: String? = null,
    /** The list [symbols] are of. */
    val list: ScanUniverse? = null,
    /** The reader's own list they are of, by id. */
    val named: String? = null,
)

/** How many stocks an unsaved rule would match now. */
sealed interface PreviewCount {
    /** What to show; empty when nothing is being edited. */
    val line: String

    data object None : PreviewCount {
        override val line = ""
    }

    data object Counting : PreviewCount {
        override val line = "Counting…"
    }

    data class Counted(val matches: Int, val checked: Int, val stocks: Int, val missing: String?) : PreviewCount {
        override val line get() = listOfNotNull("$matches match", "$checked of $stocks checked", missing).joinToString(" · ")
    }

    /** [so] far: more of what it is counted from is on the way. */
    data class StillLoading(val so: PreviewCount) : PreviewCount {
        override val line get() = if (so.line.endsWith(".")) "${so.line} Still loading." else "${so.line} · still loading"
    }

    /** Nothing could be counted, which is not the same as no match. */
    data class NotAvailable(val why: String? = null) : PreviewCount {
        override val line get() = listOfNotNull("Count not available", why).joinToString(" · ")
    }
}

/**
 * Counts the matches of the latest rule given to [ask], over what the phone holds: no server is asked.
 * [heldEvents] and [stocks] must ask none either. It counts again when [changes] says more has arrived,
 * at most once in [RECOUNT_MS][ScanPreview.RECOUNT_MS], ending on the latest.
 */
class ScanPreview(
    scope: CoroutineScope,
    private val facts: FactsRepository?,
    private val heldEvents: suspend () -> PriceEvents?,
    private val stocks: suspend () -> HeldStocks,
    private val clock: () -> Long = System::currentTimeMillis,
    dispatcher: CoroutineDispatcher = Dispatchers.Default,
    changes: Flow<Any?> = flowOf(Unit),
    loading: Flow<Loading> = flowOf(Loading()),
    /** Sessions of daily files loaded, where the scans are still loading them, as in [ScanResults.loadedSessions]. */
    private val loadedSessions: () -> Int? = { null },
) {
    private val asked = MutableStateFlow<ScanRule?>(null)

    /** True from a new rule until its first count: the page's scans, which nobody sees meanwhile, let it go first. */
    val counting = MutableStateFlow(false)

    private val counted = asked
        .transformLatest { rule ->
            if (rule == null) return@transformLatest emit(PreviewCount.None)
            counting.value = true
            try {
                emit(PreviewCount.Counting)
                delay(QUIET_MS)
                changes.conflate().collect {
                    emit(
                        try {
                            count(rule)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: NotEnoughMemory) {
                            PreviewCount.NotAvailable(NO_MEMORY)
                        } catch (_: Exception) {
                            PreviewCount.NotAvailable()
                        },
                    )
                    counting.value = false
                    delay(RECOUNT_MS)
                }
            } finally {
                counting.value = false
            }
        }

    /** Counted only while somebody collects, so that nothing runs once the screen is gone. */
    val count: StateFlow<PreviewCount> = combine(counted, loading) { count, loading ->
        val rule = asked.value
        // More prices do not help where there is no memory for them.
        val final = count is PreviewCount.Counted || count is PreviewCount.NotAvailable && count.why != NO_MEMORY
        if (final && rule != null && loading.affects(rule)) PreviewCount.StillLoading(count) else count
    }
        .flowOn(dispatcher)
        .stateIn(scope, SharingStarted.WhileSubscribed(), PreviewCount.None)

    fun ask(rule: ScanRule?) {
        asked.value = rule
    }

    private suspend fun count(rule: ScanRule): PreviewCount {
        if (rule.unreadable != null || rule.isEmpty) return PreviewCount.NotAvailable()
        val held = stocks()
        if (held.problem != null) return PreviewCount.NotAvailable(NO_MEMORY)
        if (held.symbols.isEmpty()) return PreviewCount.NotAvailable("no stocks to check")
        // "sort by" and "top" order and cut the list; they do not say what matches.
        val whole = rule.copy(formula = rule.formula?.copy(sort = null, top = null))
        val results = evaluateScans(held.symbols, held.bars, listOf(whole), facts, heldEvents, clock(), heldOnly = true)
        val matches = results.hits[whole.id].orEmpty().size
        // An "or" can pass a stock that could not be judged on every part.
        val checked = maxOf(results.judged(listOf(whole)), matches)
        val missing = missing(whole, results, checked)
        if (checked == 0 && needsNifty(whole) && results.fresh.values.none { it.strength } && results.data?.nifty.isNullOrEmpty()) {
            return PreviewCount.NotAvailable(NO_NIFTY)
        }
        loadedSessions()?.takeIf { checked == 0 }?.let { PriceLoad.shortNote(it, whole.minBars) }?.let { return PreviewCount.NotAvailable("not checked yet. $it") }
        return if (checked == 0) PreviewCount.NotAvailable(missing) else PreviewCount.Counted(matches, checked, results.universe, missing)
    }

    private fun missing(rule: ScanRule, results: ScanResults, checked: Int): String? {
        val notes = ArrayList<String>()
        LeftOut.note(results.leftOut(listOf(rule)))?.let(notes::add)
        results.missingNote(listOf(rule))?.let(notes::add)
        results.gapNote(listOf(rule))?.let(notes::add)
        results.nameNote(listOf(rule))?.let(notes::add)
        if (checked >= results.universe) return notes.joinToString(" ").ifEmpty { null }
        val fresh = results.fresh.values
        if (rule.formula?.facts.orEmpty().any { it in ScanResults.STRENGTH_FACTS } && fresh.none { it.strength }) {
            notes += "The Nifty's prices are not on the phone."
        }
        val noAccounts = when {
            !rule.needsAccounts -> 0
            rule.accountsOnly -> results.universe - fresh.count { it.accounts }
            else -> fresh.count { !it.accounts }
        }
        if (noAccounts > 0) notes += "Accounts for $noAccounts not on the phone."
        val noPrices = results.universe - fresh.size
        if (!rule.accountsOnly && noPrices > 0) notes += "Recent prices for $noPrices not on the phone."
        val short = fresh.count { it.bars < rule.minBars }
        if (short > 0) notes += "Too little history for $short."
        return notes.joinToString(" ").ifEmpty { null }
    }

    private fun needsNifty(rule: ScanRule) = rule.formula != null &&
        (rule.formula.facts.any { it in ScanResults.STRENGTH_FACTS } || rule.formula.uses(Formula.Series.BETA))

    private companion object {
        const val NO_NIFTY = "It compares with the Nifty, whose prices are not on this phone yet. It can be counted after the page has loaded."

        /** How long the rule must stay as it is before it is counted. */
        const val QUIET_MS = 400L
        const val NO_MEMORY = "not enough free memory for so many stocks"

        /** Bars arrive one stock at a time; this is how often they are counted again. */
        const val RECOUNT_MS = 2_000L
    }
}
