package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import android.content.Context
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.scan.AlertList
import com.abhinavxt.newsforge.core.scan.AlertTrouble
import com.abhinavxt.newsforge.core.scan.ScanAlerts
import com.abhinavxt.newsforge.core.scan.ScanEngine
import com.abhinavxt.newsforge.core.scan.ScanRule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate

/**
 * Which names the scans cover.
 *
 * Followed names always; an index adds its constituents, whose bars fill in a few per
 * sync — a fresh Nifty 100 takes a few hours of background syncs to be fully scannable,
 * a Nifty 500 about a day. After that one request a day keeps an index current.
 */
enum class ScanUniverse(val label: String, val index: String?) {
    FOLLOWED("Followed", null),
    NIFTY_50("Nifty 50", "NIFTY 50"),
    NEXT_50("Next 50", "NIFTY NEXT 50"),
    NIFTY_100("Nifty 100", "NIFTY 100"),
    NIFTY_200("Nifty 200", "NIFTY 200"),
    NIFTY_500("Nifty 500", "NIFTY 500"),
    /** Every company share in NSE's daily file; priced from the files alone. */
    ALL("All NSE stocks", null),
    ;

    val alertList: AlertList get() = when (this) {
        FOLLOWED -> AlertList.FOLLOWED
        ALL -> AlertList.ALL
        else -> AlertList.INDEX
    }

    companion object {
        /** For screens that fetch two years or a company page for every stock while you wait. */
        val QUICK = listOf(FOLLOWED, NIFTY_50, NEXT_50, NIFTY_100)
    }
}

/** Tell the reader when a stock of [list] newly enters the scan [ruleId]; one for each scan. */
data class ScanAlert(val ruleId: String, val list: ScanUniverse)

/** See [ScanPreferences.trouble]. */
data class AlertProblem(val kind: AlertTrouble, val session: LocalDate, val times: Int)

/** The reader's own list shown on the Scans page; its name is kept to say which one was deleted. */
data class ChosenList(val id: String, val name: String)

data class ScanSettings(
    val universe: ScanUniverse = ScanUniverse.FOLLOWED,
    val custom: List<ScanRule> = emptyList(),
    val morningDigest: Boolean = true,
    val closeDigest: Boolean = true,
    /** Rule ids the digests report on; empty means the ready-made pipes. */
    val digestRules: Set<String> = emptySet(),
    /** Every fresh bullish hit at the close becomes a small paper trade. */
    val paperTrade: Boolean = false,
    /** May hold a deleted scan's alert, so that Undo brings it back; read [activeAlerts]. */
    val alerts: List<ScanAlert> = emptyList(),
    /** Shown on the Scans page in place of [universe], which digests and alerts still cover. */
    val namedList: ChosenList? = null,
) {
    /** The scan [id], saved or ready-made; null when it was deleted. */
    fun rule(id: String): ScanRule? = (custom + ScanRule.BUILT_IN + ScanRule.MOVES + ScanRule.SCREENS).firstOrNull { it.id == id }

    /** [id] while there is such a scan, else the first ready-made one. */
    fun chosen(id: String): String = rule(id)?.id ?: ScanRule.PRESETS.first().id

    /** Why the scan [ruleId]'s alert cannot be set to [list]; null when it can. */
    fun alertRefusal(ruleId: String, list: ScanUniverse): String? {
        val rule = rule(ruleId) ?: return "That scan is no longer saved."
        if (ScanAlerts.timing(rule, list.alertList) == null) return ScanAlerts.timingNote(rule, list.alertList)
        val others = activeAlerts().filter { it.second.ruleId != ruleId }
        if (others.size < ScanPreferences.MAX_ALERTS) return null
        return "At most ${ScanPreferences.MAX_ALERTS} scans can alert. Alerts are on for ${others.joinToString(", ") { it.first.name }}. Turn one off first, under Scan alerts further down."
    }

    /** The alert a tapped notification names; null for one that is not on. Its list is shown, the chosen one stays. */
    fun opened(ruleId: String, list: String?): ScanAlert? = alerts.firstOrNull { it.ruleId == ruleId && it.list.name == list }

    /** The alerts whose scan is there, each with its scan. */
    fun activeAlerts(): List<Pair<ScanRule, ScanAlert>> = alerts.mapNotNull { a -> rule(a.ruleId)?.let { it to a } }
}

/** Scan settings, on SharedPreferences, behind a [StateFlow] for the screen and the worker. */
class ScanPreferences(private val prefs: SharedPreferences, private val alertStates: ScanAlertStore? = null) {

    constructor(context: Context, alertStates: ScanAlertStore) :
        this(context.applicationContext.getSharedPreferences("scans", Context.MODE_PRIVATE), alertStates)

    private val state = MutableStateFlow(read())

    val settings: StateFlow<ScanSettings> = state.asStateFlow()

    fun current(): ScanSettings = state.value

    fun setUniverse(universe: ScanUniverse) = update { it.copy(universe = universe, namedList = null) }

    fun setNamedList(list: ChosenList) = update { it.copy(namedList = list) }

    fun setMorningDigest(enabled: Boolean) = update { it.copy(morningDigest = enabled) }

    fun setCloseDigest(enabled: Boolean) = update { it.copy(closeDigest = enabled) }

    fun setPaperTrade(enabled: Boolean) = update { it.copy(paperTrade = enabled) }

    fun addCustom(rule: ScanRule) = update { it.copy(custom = it.custom + rule) }

    fun removeCustom(id: String) = update { it.copy(custom = it.custom.filterNot { r -> r.id == id }) }

    /** Puts a deleted scan back at [position]; nothing when its id is there again. */
    fun restoreCustom(rule: ScanRule, position: Int) = update { s ->
        if (s.custom.any { it.id == rule.id }) s
        else s.copy(custom = s.custom.toMutableList().apply { add(position.coerceIn(0, size), rule) })
    }

    /**
     * Puts [rule] where the saved scan with its id is.
     *
     * @return whether what it matches changed; null when there is no such scan.
     */
    @Synchronized
    fun replaceCustom(rule: ScanRule): Boolean? {
        val old = state.value.custom.firstOrNull { it.id == rule.id } ?: return null
        val changed = !old.sameConditions(rule)
        // Stored in the same write as the rule, so that a kill cannot keep one without the other.
        val owed = if (changed) pending() + "${rule.id}$AT${nextCustomId()}" else null
        if (changed) forgetRang(rule.id)
        update(owed) { it.copy(custom = it.custom.map { r -> if (r.id == rule.id) rule else r }) }
        return changed
    }

    /**
     * Gives [forget] each scan whose conditions were replaced and whose old records may still be there.
     * One that fails, or that the app dies during, is given again next time.
     */
    suspend fun finishForgetting(forget: suspend (String) -> Unit) = forgetting.withLock {
        for (entry in pending()) {
            forget(entry.substringBefore(AT))
            synchronized(this) { prefs.edit().putStringSet(KEY_FORGET, pending() - entry).apply() }
        }
    }

    private val forgetting = Mutex()

    private fun pending(): Set<String> = prefs.getStringSet(KEY_FORGET, null).orEmpty().toSet()

    /**
     * Turns the alert of the scan [ruleId] on, or moves it to another [list], which begins it afresh.
     *
     * @return why it was refused; null when done.
     */
    @Synchronized
    fun setAlert(ruleId: String, list: ScanUniverse): String? {
        val settings = state.value
        settings.alertRefusal(ruleId, list)?.let { return it }
        val old = settings.alerts.firstOrNull { it.ruleId == ruleId }
        if (old?.list == list) return null
        var others = settings.alerts.filter { it.ruleId != ruleId }
        // A deleted scan's entry gives way only when its room is needed.
        if (others.size >= MAX_ALERTS) others = others.filter { settings.rule(it.ruleId) != null }
        val alert = ScanAlert(ruleId, list)
        // What a check still running wrote after the alert was last off.
        alertStates?.remove(alert)
        old?.let { alertStates?.remove(it) }
        forgetRang(ruleId)
        update { it.copy(alerts = others + alert) }
        return null
    }

    @Synchronized
    fun removeAlert(ruleId: String) {
        state.value.alerts.filter { it.ruleId == ruleId }.forEach { alertStates?.remove(it) }
        forgetRang(ruleId)
        update { s -> s.copy(alerts = s.alerts.filter { it.ruleId != ruleId }) }
    }

    /** The stocks [alert] has told of for [session], newest first. */
    fun rang(alert: ScanAlert, session: LocalDate): List<String> {
        val raw = prefs.getString(rangKey(alert), null) ?: return emptyList()
        if (raw.substringBefore('|') != session.toEpochDay().toString()) return emptyList()
        return SymbolRenames.current(raw.substringAfter('|').split(','))
    }

    fun setRang(alert: ScanAlert, session: LocalDate, symbols: List<String>) =
        prefs.edit().putString(rangKey(alert), "${session.toEpochDay()}|${symbols.joinToString(",")}").apply()

    private fun rangKey(alert: ScanAlert) = "$KEY_RANG${alert.ruleId}|${alert.list.name}"

    /** The stocks [alert] passes over once because a price history was corrected, noted in the last week. */
    fun skipped(alert: ScanAlert, today: LocalDate): List<String> {
        val raw = prefs.getString(skippedKey(alert), null) ?: return emptyList()
        if (raw.substringBefore('|').toLong() < today.toEpochDay() - 7) return emptyList()
        return SymbolRenames.current(raw.substringAfter('|').split(','))
    }

    fun setSkipped(alert: ScanAlert, today: LocalDate, symbol: String) =
        prefs.edit().putString(skippedKey(alert), "${today.toEpochDay()}|${(skipped(alert, today) - symbol + symbol).joinToString(",")}").apply()

    private fun skippedKey(alert: ScanAlert) = "skipped:${alert.ruleId}|${alert.list.name}"

    /** What kept [alert] from being checked, in which session and how many times; null when nothing did. */
    fun trouble(alert: ScanAlert): AlertProblem? = prefs.getString(troubleKey(alert), null)?.split('|')?.let { (kind, day, times) ->
        AlertTrouble.entries.firstOrNull { it.name == kind }?.let { AlertProblem(it, LocalDate.ofEpochDay(day.toLong()), times.toInt()) }
    }

    /** Null when it was checked after all. */
    fun setTrouble(alert: ScanAlert, problem: AlertProblem?) =
        prefs.edit().putString(troubleKey(alert), problem?.run { "${kind.name}|${session.toEpochDay()}|$times" }).apply()

    private fun troubleKey(alert: ScanAlert) = "$KEY_TROUBLE${alert.ruleId}|${alert.list.name}"

    private fun forgetRang(ruleId: String) = ScanUniverse.entries.map { ScanAlert(ruleId, it) }
        .forEach { prefs.edit().remove(rangKey(it)).remove(troubleKey(it)).remove(skippedKey(it)).apply() }

    /** The day missing company pages were last asked for on behalf of the alerts. */
    var lastAlertPagesDay: Long
        get() = prefs.getLong(KEY_ALERT_PAGES_DAY, -1L)
        set(value) = prefs.edit().putLong(KEY_ALERT_PAGES_DAY, value).apply()

    /** A blank name is ignored. */
    fun renameCustom(id: String, name: String) {
        val clean = name.trim().take(MAX_NAME)
        if (clean.isNotEmpty()) update { it.copy(custom = it.custom.map { r -> if (r.id == id) r.copy(name = clean) else r }) }
    }

    /** Adds a copy of the saved scan [id] under a new id; null when there is no such scan. */
    @Synchronized
    fun duplicateCustom(id: String): ScanRule? {
        val source = state.value.custom.firstOrNull { it.id == id } ?: return null
        val copy = source.copy(id = nextCustomId(), name = "Copy of ${source.name}".take(MAX_NAME))
        addCustom(copy)
        return copy
    }

    /** Whether [rule] still matches what it did when it was read: a run can outlast an edit. */
    fun isCurrent(rule: ScanRule): Boolean = !rule.custom || state.value.custom.any { it.id == rule.id && it.sameConditions(rule) }

    private var lastId = 0L

    /** A fresh id for a reader's pipe, also when two are asked for in one millisecond. */
    @Synchronized
    fun nextCustomId(): String {
        lastId = maxOf(System.currentTimeMillis(), lastId + 1)
        return "${ScanRule.CUSTOM_PREFIX}$lastId"
    }

    var lastMorningDay: Long
        get() = prefs.getLong(KEY_MORNING_DAY, -1L)
        set(value) = prefs.edit().putLong(KEY_MORNING_DAY, value).apply()

    /** The last session whose bars were added to the whole index in one go. */
    var lastBarsDay: Long
        get() = prefs.getLong(KEY_BARS_DAY, -1L)
        set(value) = prefs.edit().putLong(KEY_BARS_DAY, value).apply()

    var lastCloseDay: Long
        get() = prefs.getLong(KEY_CLOSE_DAY, -1L)
        set(value) = prefs.edit().putLong(KEY_CLOSE_DAY, value).apply()

    /** Cached constituents of [index], and when they were fetched. */
    fun members(index: String): Pair<List<String>, Long> {
        val raw = prefs.getString("$KEY_MEMBERS$index", null).orEmpty()
        val at = prefs.getLong("$KEY_MEMBERS_AT$index", 0L)
        return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() } to at
    }

    fun setMembers(index: String, symbols: List<String>, atMillis: Long) {
        prefs.edit()
            .putString("$KEY_MEMBERS$index", symbols.joinToString(","))
            .putLong("$KEY_MEMBERS_AT$index", atMillis)
            .apply()
    }

    /** One at a time, so that of two writes neither is lost. */
    @Synchronized
    private fun update(owed: Set<String>? = null, change: (ScanSettings) -> ScanSettings) {
        val next = change(state.value)
        state.value = next
        prefs.edit()
            .putString(KEY_UNIVERSE, next.universe.name)
            .putString(KEY_LIST_ID, next.namedList?.id)
            .putString(KEY_LIST_NAME, next.namedList?.name)
            .putString(KEY_CUSTOM, ScanEngine.encodeCustom(next.custom))
            .putBoolean(KEY_MORNING, next.morningDigest)
            .putBoolean(KEY_CLOSE, next.closeDigest)
            .putBoolean(KEY_PAPER, next.paperTrade)
            .putStringSet(KEY_DIGEST_RULES, next.digestRules)
            .putString(KEY_ALERTS, next.alerts.joinToString("\n") { "${it.ruleId}|${it.list.name}" })
            .apply { if (owed != null) putStringSet(KEY_FORGET, owed) }
            .apply()
    }

    private fun read() = ScanSettings(
        universe = ScanUniverse.entries.firstOrNull { it.name == prefs.getString(KEY_UNIVERSE, null) }
            ?: ScanUniverse.FOLLOWED,
        namedList = prefs.getString(KEY_LIST_ID, null)?.let { ChosenList(it, prefs.getString(KEY_LIST_NAME, null).orEmpty()) },
        custom = ScanEngine.decodeCustom(prefs.getString(KEY_CUSTOM, null)),
        morningDigest = prefs.getBoolean(KEY_MORNING, true),
        closeDigest = prefs.getBoolean(KEY_CLOSE, true),
        paperTrade = prefs.getBoolean(KEY_PAPER, false),
        digestRules = prefs.getStringSet(KEY_DIGEST_RULES, emptySet()).orEmpty(),
        alerts = prefs.getString(KEY_ALERTS, null).orEmpty().lines().mapNotNull { line ->
            val list = ScanUniverse.entries.firstOrNull { it.name == line.substringAfter('|') } ?: return@mapNotNull null
            ScanAlert(line.substringBefore('|'), list)
        },
    )

    // A deleted scan's alert is dropped here, when the app's process next starts: Undo does not outlive it.
    init {
        val s = state.value
        if (s.activeAlerts().size < s.alerts.size) update { it.copy(alerts = s.activeAlerts().map { a -> a.second }) }
        alertStates?.keepOnly(state.value.alerts)
    }

    companion object {
        const val MAX_NAME = 40
        const val MAX_ALERTS = 10

        private const val KEY_ALERTS = "alerts"
        private const val KEY_ALERT_PAGES_DAY = "last_alert_pages_day"

        private const val KEY_RANG = "rang:"
        private const val KEY_TROUBLE = "trouble:"
        private const val KEY_FORGET = "forget"
        private const val AT = "@"
        private const val KEY_UNIVERSE = "universe"
        private const val KEY_LIST_ID = "named_list"
        private const val KEY_LIST_NAME = "named_list_name"
        private const val KEY_CUSTOM = "custom"
        private const val KEY_MORNING = "morning_digest"
        private const val KEY_CLOSE = "close_digest"
        private const val KEY_PAPER = "paper_trade"
        private const val KEY_DIGEST_RULES = "digest_rules"
        private const val KEY_MORNING_DAY = "last_morning_day"
        private const val KEY_BARS_DAY = "last_bars_day"
        private const val KEY_CLOSE_DAY = "last_close_day"
        private const val KEY_MEMBERS = "members:"
        private const val KEY_MEMBERS_AT = "members_at:"
    }
}
