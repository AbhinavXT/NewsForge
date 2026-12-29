package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import android.content.Context
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.research.ForecastDraft
import java.util.Locale

/**
 * The reader's own forecast figures, one set a stock and a line each. Every change is applied at once,
 * which Android writes out before the app can be stopped; [saved] says whether the disk took it. A line
 * that does not read is kept.
 */
class ForecastRepository(private val prefs: SharedPreferences, private val clock: () -> Long = System::currentTimeMillis) {

    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("forecasts", Context.MODE_PRIVATE))

    fun get(symbol: String): ForecastDraft = key(symbol).let { s -> drafts().firstOrNull { it.symbol == s } ?: ForecastDraft(s) }

    /** Replaces the stock's figures; a draft with nothing changed removes them. Safe on the main thread. */
    @Synchronized
    fun set(draft: ForecastDraft) {
        val next = draft.copy(symbol = key(draft.symbol), at = clock())
        val (same, others) = parsed().partition { it.second?.symbol == next.symbol }
        val all = others.map { it.first } + listOfNotNull(next.takeUnless { it.isEmpty }?.encode())
        val edit = prefs.edit().putString(KEY, all.joinToString("\n"))
        // Figures kept under a share's old name beside newer ones were never on screen: put aside, not dropped.
        val hidden = if (same.any { !underOld(it.first) }) same.map { it.first }.filter(::underOld) else emptyList()
        if (hidden.isNotEmpty()) edit.putString(ASIDE + next.symbol, hidden.joinToString("\n"))
        edit.apply()
    }

    private fun underOld(line: String): Boolean =
        runCatching { SymbolRenames.isOld(org.json.JSONObject(line).getString("s")) }.getOrDefault(false)

    /** Waits for the disk, so not for the main thread. False when what was set could not be written. */
    fun saved(): Boolean = prefs.edit().commit()

    fun export(): String = prefs.getString(KEY, null).orEmpty()

    /** Adds what [raw] has for stocks with nothing here; the phone's own figures win. Returns how many stocks. */
    @Synchronized
    fun restore(raw: String): Int {
        val here = parsed().map { it.first }
        val have = drafts().mapTo(HashSet()) { it.symbol }
        val new = raw.lines().filter { it.isNotBlank() && it !in here }.sortedBy(::underOld).distinctBy { ForecastDraft.decode(it)?.symbol ?: it }
            .filter { ForecastDraft.decode(it)?.symbol !in have }
        if (new.isEmpty() || !write(here + new)) return 0
        return new.count { ForecastDraft.decode(it) != null }
    }

    /** The stored lines and what each reads as, parsed once for each stored text. */
    private var cache: Pair<String, List<Pair<String, ForecastDraft?>>> = "" to emptyList()

    @Synchronized
    private fun parsed(): List<Pair<String, ForecastDraft?>> {
        val raw = export()
        if (raw != cache.first) cache = raw to raw.lines().filter { it.isNotBlank() }.map { it to ForecastDraft.decode(it) }
        return cache.second
    }

    private fun drafts(): List<ForecastDraft> = SymbolRenames.unshadowed(
        parsed().mapNotNull { (line, draft) -> draft?.let { underOld(line) to it } },
    ) { it.symbol }

    private fun write(next: List<String>): Boolean {
        val before = prefs.getString(KEY, null)
        if (prefs.edit().putString(KEY, next.joinToString("\n")).commit()) return true
        // The memory copy changes even when the disk does not.
        prefs.edit().putString(KEY, before).apply()
        return false
    }

    private fun key(symbol: String) = symbol.trim().uppercase(Locale.US)

    private companion object {
        const val KEY = "forecasts"
        const val ASIDE = "aside_"
    }
}
