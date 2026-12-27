package com.abhinavxt.newsforge.data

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
        val others = parsed().filter { it.second?.symbol != next.symbol }.map { it.first }
        val all = others + listOfNotNull(next.takeUnless { it.isEmpty }?.encode())
        prefs.edit().putString(KEY, all.joinToString("\n")).apply()
    }

    /** Waits for the disk, so not for the main thread. False when what was set could not be written. */
    fun saved(): Boolean = prefs.edit().commit()

    fun export(): String = prefs.getString(KEY, null).orEmpty()

    /** Adds what [raw] has for stocks with nothing here; the phone's own figures win. Returns how many stocks. */
    @Synchronized
    fun restore(raw: String): Int {
        val here = parsed().map { it.first }
        val have = drafts().mapTo(HashSet()) { it.symbol }
        val new = raw.lines().filter { it.isNotBlank() && it !in here }.distinctBy { ForecastDraft.decode(it)?.symbol ?: it }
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

    private fun drafts(): List<ForecastDraft> = parsed().mapNotNull { it.second }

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
    }
}
