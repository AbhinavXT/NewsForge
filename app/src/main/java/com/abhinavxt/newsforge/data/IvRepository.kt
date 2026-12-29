package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import android.content.Context
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.quote.IvDay
import com.abhinavxt.newsforge.core.quote.IvHistory
import com.abhinavxt.newsforge.core.quote.OptionLadder
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant

/** One implied-volatility reading a day per underlying. NSE publishes no history of it, so the app keeps its own. */
class IvRepository(private val prefs: SharedPreferences, private val market: MarketDataRepository, private val clock: () -> Long = System::currentTimeMillis) {
    constructor(context: Context, market: MarketDataRepository) :
        this(context.applicationContext.getSharedPreferences("iv", Context.MODE_PRIVATE), market)

    init {
        renameReadings(prefs)
    }

    fun days(symbol: String): List<IvDay> = IvHistory.decode(prefs.getString(symbol, null))

    /** The day the after-close readings were last taken. */
    var lastDay: Long
        get() = prefs.getLong(KEY_DAY, -1L)
        set(value) = prefs.edit().putLong(KEY_DAY, value).apply()

    /** Takes the latest reading and returns every day held. [loaded] is a chain already on hand. */
    suspend fun refresh(symbol: String, loaded: OptionLadder? = null): List<IvDay> {
        val now = Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE)
        // Before the open the chain still shows the last session, which is already kept under its own day.
        if (!MarketClock.isTradingDay(now.toLocalDate()) || now.toLocalTime() < MarketClock.OPEN_TIME) return days(symbol)
        val any = loaded ?: market.optionLadder(symbol) ?: return days(symbol)
        val expiry = IvHistory.expiryFor(any.expiries, now.toLocalDate()) ?: return days(symbol)
        val ladder = if (any.expiry == expiry) any else market.optionLadder(symbol, expiry) ?: return days(symbol)
        // The older chain call can answer with another expiry than the one asked for.
        val iv = ladder.takeIf { it.expiry == expiry }?.let(IvHistory::atm) ?: return days(symbol)
        return keep(symbol, IvDay(now.toLocalDate(), iv))
    }

    @Synchronized
    private fun keep(symbol: String, day: IvDay): List<IvDay> =
        IvHistory.merge(days(symbol), day).also { prefs.edit().putString(symbol, IvHistory.encode(it)).apply() }

    private companion object {
        /** Lower case, so it can never be a stock's symbol. */
        const val KEY_DAY = "last_day"
    }
}

/** These readings cannot be fetched again: a renamed share's move to its new name, day by day, the new name's winning. */
internal fun renameReadings(prefs: SharedPreferences) {
    for ((old, new) in SymbolRenames.OLD_TO_NEW) {
        val theirs = prefs.getString(old, null) ?: continue
        val all = IvHistory.decode(prefs.getString(new, null)).fold(IvHistory.decode(theirs), IvHistory::merge)
        prefs.edit().putString(new, IvHistory.encode(all)).remove(old).apply()
    }
}
