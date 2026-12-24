package com.abhinavxt.newsforge.data

import android.content.Context
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.LocalDate

/** The exchange's holiday list, kept so [MarketClock] knows it before any network answers. */
class HolidayRepository(context: Context, private val extras: () -> MarketExtrasRepository) {
    private val prefs = context.applicationContext.getSharedPreferences("holidays", Context.MODE_PRIVATE)

    init {
        MarketClock.holidays = prefs.getStringSet(KEY_DAYS, emptySet()).orEmpty()
            .mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.toSet()
    }

    /** At most weekly. The last list stays when the exchange will not answer. */
    suspend fun refresh(nowMillis: Long = System.currentTimeMillis()) {
        if (nowMillis - prefs.getLong(KEY_AT, 0L) < MAX_AGE_MS) return
        val days = extras().tradingHolidays()?.takeIf { it.isNotEmpty() } ?: return
        // Each list is one year's; the older ones still say which past days had no session.
        val all = MarketClock.holidays + days
        MarketClock.holidays = all
        prefs.edit().putStringSet(KEY_DAYS, all.map { it.toString() }.toSet()).putLong(KEY_AT, nowMillis).apply()
    }

    private companion object {
        const val KEY_DAYS = "days"
        const val KEY_AT = "at"
        const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    }
}
