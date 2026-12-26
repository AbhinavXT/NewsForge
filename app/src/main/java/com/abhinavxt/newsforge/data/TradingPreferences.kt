package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.plan.putBack
import android.content.Context
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.plan.Journal
import com.abhinavxt.newsforge.core.kite.KiteFill
import com.abhinavxt.newsforge.core.plan.BrokerTrades
import com.abhinavxt.newsforge.core.plan.JournalEntry
import com.abhinavxt.newsforge.core.plan.Mistake
import com.abhinavxt.newsforge.core.scan.SignalTracker
import com.abhinavxt.newsforge.core.scan.TrackedSignal
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class TradingSettings(
    /** What one trade may lose, ₹. */
    val riskRupees: Double = 2000.0,
    /** Capital one trade may use, ₹; 0 for no cap. */
    val maxCapital: Double = 0.0,
    /** All the money set aside for trading, ₹; 0 until the reader says. */
    val totalCapital: Double = 0.0,
    /** Closed losses in one day that mean stop, ₹; 0 for none. */
    val dayLossLimit: Double = 0.0,
    val liveScanAlerts: Boolean = true,
    val rangeBreakAlerts: Boolean = true,
    val preOpenAlert: Boolean = true,
)

/**
 * The trader's own numbers and records: risk per trade, alert switches, the journal and
 * the paper-tracked signals. SharedPreferences, behind flows, like the other settings.
 */
class TradingPreferences(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("trading", Context.MODE_PRIVATE))

    private val settingsState = MutableStateFlow(readSettings())
    private val journalState = MutableStateFlow(Journal.decode(prefs.getString(KEY_JOURNAL, null)))
    private val trackedState = MutableStateFlow(SignalTracker.decode(prefs.getString(KEY_TRACKED, null)))

    val settings: StateFlow<TradingSettings> = settingsState.asStateFlow()
    val journal: StateFlow<List<JournalEntry>> = journalState.asStateFlow()
    val tracked: StateFlow<List<TrackedSignal>> = trackedState.asStateFlow()

    /** Names with a logged trade still open, so their prices are kept fresh. */
    fun openSymbols(): Set<String> = journalState.value.filter { it.open }.map { it.symbol }.toSet()

    fun current(): TradingSettings = settingsState.value

    fun update(change: (TradingSettings) -> TradingSettings) {
        val next = change(settingsState.value)
        settingsState.value = next
        prefs.edit()
            .putFloat(KEY_RISK, next.riskRupees.toFloat())
            .putFloat(KEY_CAPITAL, next.maxCapital.toFloat())
            .putFloat(KEY_TOTAL, next.totalCapital.toFloat())
            .putFloat(KEY_DAY_LOSS, next.dayLossLimit.toFloat())
            .putBoolean(KEY_LIVE, next.liveScanAlerts)
            .putBoolean(KEY_ORB, next.rangeBreakAlerts)
            .putBoolean(KEY_PREOPEN, next.preOpenAlert)
            .apply()
    }

    @Synchronized
    fun addTrade(entry: JournalEntry) = saveJournal(journalState.value + entry)

    /** Adds the broker's fills to the journal. */
    @Synchronized
    fun addFills(fills: List<KiteFill>, charges: Map<String, Double>): BrokerTrades.Result =
        BrokerTrades.apply(journalState.value, fills, charges).also { saveJournal(it.entries) }

    /** @param stop null for none. */
    @Synchronized
    fun setPlan(id: Long, setup: String, stop: Double?) =
        saveJournal(journalState.value.map { if (it.id == id) it.copy(setup = setup, stop = stop ?: it.entry) else it })

    @Synchronized
    fun closeTrade(id: Long, exit: Double, atMillis: Long) = saveJournal(
        journalState.value.map { if (it.id == id) it.copy(exit = exit, closedAtMillis = atMillis) else it }
    )

    @Synchronized
    fun setQuantity(id: Long, shares: Int) = saveJournal(journalState.value.map { if (it.id == id) it.copy(quantity = shares) else it })

    @Synchronized
    fun setMistakes(id: Long, mistakes: Set<Mistake>) = saveJournal(journalState.value.map { if (it.id == id) it.copy(mistakes = mistakes) else it })

    fun exportJournal(): String = Journal.encode(journalState.value)

    /** Adds logged trades this journal does not have; returns how many. */
    @Synchronized
    fun restoreJournal(raw: String): Int {
        val have = journalState.value.map { it.id }.toSet()
        val fresh = Journal.decode(raw).filter { it.id !in have }
        if (fresh.isNotEmpty()) saveJournal((journalState.value + fresh).sortedBy { it.openedAtMillis })
        return fresh.size
    }

    @Synchronized
    fun deleteTrade(id: Long) = saveJournal(journalState.value.filterNot { it.id == id })

    @Synchronized
    fun putBackTrade(entry: JournalEntry, index: Int) = saveJournal(journalState.value.putBack(index, entry) { it.id == entry.id })

    @Synchronized
    fun track(signals: List<TrackedSignal>, stillCurrent: (TrackedSignal) -> Boolean = { true }) {
        // Asked under the same lock as forgetTracked: an edit made while a check ran cannot slip between.
        val current = signals.filter(stillCurrent)
        if (current.isEmpty()) return
        val next = SignalTracker.record(trackedState.value, current)
        trackedState.value = next
        prefs.edit().putString(KEY_TRACKED, SignalTracker.encode(next)).apply()
    }

    /** Drops the live record of [ruleId]: its conditions changed, so the old signals are another rule's. */
    @Synchronized
    fun forgetTracked(ruleId: String) {
        val next = trackedState.value.filterNot { it.ruleId == ruleId }
        trackedState.value = next
        prefs.edit().putString(KEY_TRACKED, SignalTracker.encode(next)).apply()
    }

    var lastPreOpenDay: Long
        get() = prefs.getLong(KEY_PREOPEN_DAY, -1L)
        set(value) = prefs.edit().putLong(KEY_PREOPEN_DAY, value).apply()

    var lastLiveScanAt: Long
        get() = prefs.getLong(KEY_LIVE_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_LIVE_AT, value).apply()

    private fun saveJournal(entries: List<JournalEntry>) {
        val kept = entries.takeLast(Journal.MAX_ENTRIES)
        journalState.value = kept
        prefs.edit().putString(KEY_JOURNAL, Journal.encode(kept)).apply()
    }

    private fun readSettings() = TradingSettings(
        riskRupees = prefs.getFloat(KEY_RISK, 2000f).toDouble(),
        maxCapital = prefs.getFloat(KEY_CAPITAL, 0f).toDouble(),
        totalCapital = prefs.getFloat(KEY_TOTAL, 0f).toDouble(),
        dayLossLimit = prefs.getFloat(KEY_DAY_LOSS, 0f).toDouble(),
        liveScanAlerts = prefs.getBoolean(KEY_LIVE, true),
        rangeBreakAlerts = prefs.getBoolean(KEY_ORB, true),
        preOpenAlert = prefs.getBoolean(KEY_PREOPEN, true),
    )

    private companion object {
        const val KEY_RISK = "risk"
        const val KEY_CAPITAL = "max_capital"
        const val KEY_TOTAL = "total_capital"
        const val KEY_DAY_LOSS = "day_loss_limit"
        const val KEY_LIVE = "live_scan_alerts"
        const val KEY_ORB = "orb_alerts"
        const val KEY_PREOPEN = "preopen_alert"
        const val KEY_JOURNAL = "journal"
        const val KEY_TRACKED = "tracked"
        const val KEY_PREOPEN_DAY = "last_preopen_day"
        const val KEY_LIVE_AT = "last_live_scan_at"
    }
}
