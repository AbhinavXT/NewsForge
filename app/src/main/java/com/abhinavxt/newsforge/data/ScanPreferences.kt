package com.abhinavxt.newsforge.data

import android.content.Context
import com.abhinavxt.newsforge.core.scan.ScanEngine
import com.abhinavxt.newsforge.core.scan.ScanRule
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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
    ;

    companion object {
        /** For screens that fetch two years or a company page for every stock while you wait. */
        val QUICK = listOf(FOLLOWED, NIFTY_50, NEXT_50, NIFTY_100)
    }
}

data class ScanSettings(
    val universe: ScanUniverse = ScanUniverse.FOLLOWED,
    val custom: List<ScanRule> = emptyList(),
    val morningDigest: Boolean = true,
    val closeDigest: Boolean = true,
    /** Rule ids the digests report on; empty means the ready-made pipes. */
    val digestRules: Set<String> = emptySet(),
    /** Every fresh bullish hit at the close becomes a small paper trade. */
    val paperTrade: Boolean = false,
)

/** Scan settings, on SharedPreferences, behind a [StateFlow] for the screen and the worker. */
class ScanPreferences(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("scans", Context.MODE_PRIVATE)

    private val state = MutableStateFlow(read())

    val settings: StateFlow<ScanSettings> = state.asStateFlow()

    fun current(): ScanSettings = state.value

    fun setUniverse(universe: ScanUniverse) = update { it.copy(universe = universe) }

    fun setMorningDigest(enabled: Boolean) = update { it.copy(morningDigest = enabled) }

    fun setCloseDigest(enabled: Boolean) = update { it.copy(closeDigest = enabled) }

    fun setPaperTrade(enabled: Boolean) = update { it.copy(paperTrade = enabled) }

    fun addCustom(rule: ScanRule) = update { it.copy(custom = it.custom + rule) }

    fun removeCustom(id: String) = update { it.copy(custom = it.custom.filterNot { r -> r.id == id }) }

    /** A fresh id for a reader's pipe. */
    fun nextCustomId(): String = "${ScanRule.CUSTOM_PREFIX}${System.currentTimeMillis()}"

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

    private fun update(change: (ScanSettings) -> ScanSettings) {
        val next = change(state.value)
        state.value = next
        prefs.edit()
            .putString(KEY_UNIVERSE, next.universe.name)
            .putString(KEY_CUSTOM, ScanEngine.encodeCustom(next.custom))
            .putBoolean(KEY_MORNING, next.morningDigest)
            .putBoolean(KEY_CLOSE, next.closeDigest)
            .putBoolean(KEY_PAPER, next.paperTrade)
            .putStringSet(KEY_DIGEST_RULES, next.digestRules)
            .apply()
    }

    private fun read() = ScanSettings(
        universe = ScanUniverse.entries.firstOrNull { it.name == prefs.getString(KEY_UNIVERSE, null) }
            ?: ScanUniverse.FOLLOWED,
        custom = ScanEngine.decodeCustom(prefs.getString(KEY_CUSTOM, null)),
        morningDigest = prefs.getBoolean(KEY_MORNING, true),
        closeDigest = prefs.getBoolean(KEY_CLOSE, true),
        paperTrade = prefs.getBoolean(KEY_PAPER, false),
        digestRules = prefs.getStringSet(KEY_DIGEST_RULES, emptySet()).orEmpty(),
    )

    private companion object {
        const val KEY_UNIVERSE = "universe"
        const val KEY_CUSTOM = "custom"
        const val KEY_MORNING = "morning_digest"
        const val KEY_CLOSE = "close_digest"
        const val KEY_PAPER = "paper_trade"
        const val KEY_DIGEST_RULES = "digest_rules"
        const val KEY_MORNING_DAY = "last_morning_day"
        const val KEY_BARS_DAY = "last_bars_day"
        const val KEY_CLOSE_DAY = "last_close_day"
        const val KEY_MEMBERS = "members:"
        const val KEY_MEMBERS_AT = "members_at:"
    }
}
