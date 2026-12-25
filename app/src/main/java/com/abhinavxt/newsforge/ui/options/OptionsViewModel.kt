package com.abhinavxt.newsforge.ui.options

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.quote.IvDay
import com.abhinavxt.newsforge.core.quote.LadderRow
import com.abhinavxt.newsforge.core.quote.OptionLadder
import com.abhinavxt.newsforge.core.quote.OptionLeg
import com.abhinavxt.newsforge.core.quote.OptionPayoff
import com.abhinavxt.newsforge.core.quote.PayoffSummary
import com.abhinavxt.newsforge.data.IvRepository
import com.abhinavxt.newsforge.data.MarketDataRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

enum class OptionsTab(val label: String) {
    CHAIN("Chain"),
    BUILDER("Payoff"),
}

/** Ready-made positions, built around the money of whatever chain is open. */
enum class OptionPreset(val label: String) {
    LONG_STRADDLE("Long straddle"),
    SHORT_STRANGLE("Short strangle"),
    BULL_CALL("Bull call spread"),
    BEAR_PUT("Bear put spread"),
    IRON_CONDOR("Iron condor"),
}

data class OptionsUiState(
    val symbol: String,
    val loading: Boolean = true,
    val failed: Boolean = false,
    val ladder: OptionLadder? = null,
    val tab: OptionsTab = OptionsTab.CHAIN,
    val legs: List<OptionLeg> = emptyList(),
    /** What the reader typed over the inferred lot, if anything. */
    val lotOverride: Int? = null,
    /** One at-the-money volatility a day, oldest first, as far back as the app has kept it. */
    val iv: List<IvDay> = emptyList(),
) {
    val lotSize: Int get() = lotOverride ?: ladder?.lotSize ?: 1

    val payoff: PayoffSummary? get() = OptionPayoff.summary(legs, lotSize, ladder?.underlying)
}

class OptionsViewModel(
    symbol: String,
    private val market: MarketDataRepository,
    private val iv: IvRepository,
) : ViewModel() {

    private val state = MutableStateFlow(OptionsUiState(symbol = symbol.ifBlank { DEFAULT }.uppercase(Locale.US)))
    val uiState: StateFlow<OptionsUiState> = state.asStateFlow()
    private var job: Job? = null

    init {
        load(expiry = null)
    }

    fun setSymbol(symbol: String) {
        val clean = symbol.trim().uppercase(Locale.US)
        if (clean.isEmpty() || clean == state.value.symbol) return
        // Legs priced off one underlying mean nothing on another.
        state.update { OptionsUiState(symbol = clean, tab = it.tab) }
        load(expiry = null)
    }

    fun setExpiry(expiry: String) {
        if (expiry == state.value.ladder?.expiry) return
        state.update { it.copy(legs = emptyList()) }
        load(expiry)
    }

    fun refresh() = load(state.value.ladder?.expiry)

    fun setTab(tab: OptionsTab) = state.update { it.copy(tab = tab) }

    fun setLot(lot: Int?) = state.update { it.copy(lotOverride = lot?.takeIf { l -> l > 0 }) }

    /** Adds a leg at the strike's last price; a second tap on the same leg adds a lot. */
    fun addLeg(row: LadderRow, call: Boolean, buy: Boolean) {
        val premium = (if (call) row.call.lastPrice else row.put.lastPrice) ?: return
        val delta = if (buy) 1 else -1
        state.update { s ->
            val index = s.legs.indexOfFirst { it.call == call && it.strike == row.strike && (it.lots > 0) == buy }
            val legs = if (index >= 0) {
                s.legs.toMutableList().also { it[index] = it[index].copy(lots = it[index].lots + delta) }
            } else {
                s.legs + OptionLeg(call, row.strike, premium, delta)
            }
            s.copy(legs = legs)
        }
    }

    fun changeLots(index: Int, by: Int) = state.update { s ->
        val leg = s.legs.getOrNull(index) ?: return@update s
        val next = leg.lots + by
        // Through zero would flip a bought leg into a written one; that is a different leg.
        if (next == 0 || (next > 0) != (leg.lots > 0)) s.copy(legs = s.legs.filterIndexed { i, _ -> i != index })
        else s.copy(legs = s.legs.toMutableList().also { it[index] = leg.copy(lots = next) })
    }

    fun removeLeg(index: Int) = state.update { s -> s.copy(legs = s.legs.filterIndexed { i, _ -> i != index }) }

    fun clearLegs() = state.update { it.copy(legs = emptyList()) }

    fun applyPreset(preset: OptionPreset) {
        val ladder = state.value.ladder ?: return
        val rows = ladder.rows
        val atm = rows.indexOfFirst { it.strike == ladder.atmStrike }.takeIf { it >= 0 } ?: return
        fun at(offset: Int) = rows.getOrNull(atm + offset)
        val step = maxOf(1, rows.size / 40).coerceAtMost(4)
        fun leg(row: LadderRow?, call: Boolean, lots: Int): OptionLeg? {
            row ?: return null
            val premium = (if (call) row.call.lastPrice else row.put.lastPrice) ?: return null
            return OptionLeg(call, row.strike, premium, lots)
        }
        val legs = when (preset) {
            OptionPreset.LONG_STRADDLE -> listOf(leg(at(0), true, 1), leg(at(0), false, 1))
            OptionPreset.SHORT_STRANGLE -> listOf(leg(at(2 * step), true, -1), leg(at(-2 * step), false, -1))
            OptionPreset.BULL_CALL -> listOf(leg(at(0), true, 1), leg(at(2 * step), true, -1))
            OptionPreset.BEAR_PUT -> listOf(leg(at(0), false, 1), leg(at(-2 * step), false, -1))
            OptionPreset.IRON_CONDOR -> listOf(
                leg(at(-4 * step), false, 1), leg(at(-2 * step), false, -1),
                leg(at(2 * step), true, -1), leg(at(4 * step), true, 1),
            )
        }
        if (legs.any { it == null }) return
        state.update { it.copy(legs = legs.filterNotNull(), tab = OptionsTab.BUILDER) }
    }

    private fun load(expiry: String?) {
        job?.cancel()
        val symbol = state.value.symbol
        job = viewModelScope.launch {
            state.update { it.copy(loading = true, failed = false) }
            val ladder = try {
                market.optionLadder(symbol, expiry)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
            state.update {
                if (it.symbol != symbol) it
                else it.copy(loading = false, failed = ladder == null, ladder = ladder ?: it.ladder)
            }
            val days = try {
                iv.refresh(symbol, ladder ?: return@launch)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                iv.days(symbol)
            }
            state.update { if (it.symbol == symbol) it.copy(iv = days) else it }
        }
    }

    companion object {
        const val DEFAULT = "NIFTY"

        fun factory(symbol: String, market: MarketDataRepository, iv: IvRepository): ViewModelProvider.Factory = viewModelFactory {
            initializer { OptionsViewModel(symbol, market, iv) }
        }
    }
}
