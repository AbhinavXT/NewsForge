package com.abhinavxt.newsforge.data

import android.content.Context
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.research.ForecastDraft
import java.util.Locale

/**
 * The reader's own forecast figures, one set a stock and a line each. Every change is committed, so a
 * killed app keeps what was typed; a line that does not read is kept.
 */
class ForecastRepository(private val prefs: SharedPreferences, private val clock: () -> Long = System::currentTimeMillis) {

    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("forecasts", Context.MODE_PRIVATE))

    fun get(symbol: String): ForecastDraft = key(symbol).let { s -> drafts().firstOrNull { it.symbol == s } ?: ForecastDraft(s) }

    /** Replaces the stock's figures; a draft with nothing changed removes them. */
    @Synchronized
    fun set(draft: ForecastDraft): Boolean {
        val next = draft.copy(symbol = key(draft.symbol), at = clock())
        return write(lines().filter { ForecastDraft.decode(it)?.symbol != next.symbol } + listOfNotNull(next.takeUnless { it.isEmpty }?.encode()))
    }

    fun export(): String = prefs.getString(KEY, null).orEmpty()

    /** Adds what [raw] has for stocks with nothing here; the phone's own figures win. Returns how many stocks. */
    @Synchronized
    fun restore(raw: String): Int {
        val here = lines()
        val have = drafts().mapTo(HashSet()) { it.symbol }
        val new = raw.lines().filter { it.isNotBlank() && it !in here }.distinctBy { ForecastDraft.decode(it)?.symbol ?: it }
            .filter { ForecastDraft.decode(it)?.symbol !in have }
        if (new.isEmpty() || !write(here + new)) return 0
        return new.count { ForecastDraft.decode(it) != null }
    }

    private fun lines(): List<String> = export().lines().filter { it.isNotBlank() }

    private fun drafts(): List<ForecastDraft> = lines().mapNotNull(ForecastDraft::decode)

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
