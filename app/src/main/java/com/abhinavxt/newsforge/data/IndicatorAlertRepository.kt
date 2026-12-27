package com.abhinavxt.newsforge.data

import android.content.Context
import com.abhinavxt.newsforge.core.scan.IndicatorAlert
import com.abhinavxt.newsforge.core.scan.IndicatorAlerts
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map

/** Indicator alerts (RSI, MACD, moving-average crosses…), on SharedPreferences behind a flow. */
class IndicatorAlertRepository(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("indicator_alerts", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(IndicatorAlerts.decode(prefs.getString(KEY, null)))
    val alerts: StateFlow<List<IndicatorAlert>> = state.asStateFlow()

    fun alertsFor(symbol: String): Flow<List<IndicatorAlert>> =
        alerts.map { list -> list.filter { it.symbol.equals(symbol, ignoreCase = true) } }

    fun armedSymbols(): Set<String> = state.value.filter { it.armed }.map { it.symbol }.toSet()

    @Synchronized
    fun add(alert: IndicatorAlert) = write(state.value.filterNot { it.id == alert.id } + alert)

    @Synchronized
    fun remove(id: String) = write(state.value.filterNot { it.id == id })

    @Synchronized
    fun rearm(id: String) = write(state.value.map { if (it.id == id) it.copy(armed = true, lastHeld = null, lastBarMillis = null, skippedDay = null) else it })

    /** [symbol]'s daily [bars] changed scale: see [IndicatorAlerts.rebased]. */
    @Synchronized
    fun rebase(symbol: String, bars: List<com.abhinavxt.newsforge.core.quote.Candle>, events: com.abhinavxt.newsforge.core.scan.EventLookup?, today: java.time.LocalDate) =
        write(state.value.map { if (it.symbol.equals(symbol, ignoreCase = true)) IndicatorAlerts.rebased(it, bars, events, today) else it })

    @Synchronized
    fun setRepeat(id: String, repeat: Boolean) = write(state.value.map { if (it.id == id) it.copy(repeat = repeat) else it })

    /**
     * Applies a check's result. Merged by id against what is stored now, so an alert
     * added or removed while the check ran is not undone by it.
     */
    @Synchronized
    fun applyCheck(checked: List<IndicatorAlert>) {
        val byId = checked.associateBy { it.id }
        write(state.value.map { current ->
            val after = byId[current.id] ?: return@map current
            // The check's state, with the reader's own setting kept.
            current.copy(armed = after.armed, lastHeld = after.lastHeld, lastFiredMillis = after.lastFiredMillis, lastBarMillis = after.lastBarMillis, skippedDay = after.skippedDay)
        })
    }

    @Synchronized
    private fun write(list: List<IndicatorAlert>) {
        prefs.edit().putString(KEY, IndicatorAlerts.encode(list)).apply()
        state.value = list
    }

    private companion object {
        const val KEY = "alerts"
    }
}
