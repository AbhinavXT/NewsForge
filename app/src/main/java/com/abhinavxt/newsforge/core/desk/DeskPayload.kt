package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import kotlin.math.abs

/**
 * A quote, and where it came from.
 *
 * Two sources fill this in: the reader's Zerodha login, which is live, and the exchange's
 * own public endpoint, which is delayed by regulation but always there. [kind] says which,
 * and it matters: it is what decides how long the quote stays worth showing.
 *
 * Every field except [symbol] is optional. A payload carrying only a last price is still
 * worth rendering.
 */
data class DeskPayload(
    val symbol: String,
    val kind: String,
    val timestampMillis: Long?,
    val ltp: Double? = null,
    val previousClose: Double? = null,
    val vwap: Double? = null,
    val dayOpen: Double? = null,
    val dayHigh: Double? = null,
    val dayLow: Double? = null,
    /**
     * The 52-week extremes, where the source happens to know them.
     *
     * Present on the exchange's index response for free, absent from Kite's quote — so
     * the desk fills these only if it has computed them from history. Optional like
     * everything else here: a payload without them is not a worse payload, it just means
     * the range has to come from stored candles instead.
     */
    val yearHigh: Double? = null,
    val yearLow: Double? = null,
    val volume: Long? = null,
    /** Volume against its own recent average, as a multiple. */
    val relativeVolume: Double? = null,
    /** False when the source gave no trade time and [timestampMillis] is only when it was fetched. */
    val timeKnown: Boolean = true,
) {

    val changePercent: Double?
        get() {
            val last = ltp ?: return null
            val base = previousClose ?: return null
            if (base == 0.0) return null
            return (last - base) / base * 100.0
        }

    /** True when the last price is above VWAP — the usual intraday bias read. */
    val aboveVwap: Boolean?
        get() {
            val last = ltp ?: return null
            val average = vwap ?: return null
            return last > average
        }

    /**
     * Where the last price sits in the day's range, 0 at the low and 1 at the high.
     *
     * Null when the range has no width — a stock at circuit or untraded would otherwise
     * divide by zero and render as a bar pinned at one end, which reads as information
     * when it is the absence of it.
     */
    val positionInDayRange: Double?
        get() {
            val last = ltp ?: return null
            val high = dayHigh ?: return null
            val low = dayLow ?: return null
            if (abs(high - low) < 1e-9) return null
            return ((last - low) / (high - low)).coerceIn(0.0, 1.0)
        }

    /**
     * Quotes go stale fast, and a stale one shown as live is worse than none.
     *
     * A price from twenty minutes ago looks exactly like a current one on screen, and
     * acting on it is precisely the mistake this feature is meant to prevent.
     */
    fun isStale(nowMillis: Long, maxAgeMillis: Long = defaultStaleMillis): Boolean {
        val at = timestampMillis ?: return true
        return nowMillis - at > maxAgeMillis
    }

    /**
     * The market is shut and this quote is from the end of its last session: there is nothing newer
     * to have, so it is not stale however old it is.
     */
    fun isLastClose(nowMillis: Long): Boolean {
        val at = timestampMillis ?: return false
        return MarketClock.phase(nowMillis) != MarketPhase.OPEN && at >= MarketClock.lastCloseMillis(nowMillis) - defaultStaleMillis
    }

    /**
     * How long this quote stays useful, which depends on where it came from.
     *
     * A broker quote is live, so five minutes old means something went wrong. Exchange web
     * data is delayed by regulation before it is even published, so the same window would
     * mark every one of them stale on arrival and the feed would show no prices at all.
     * The wider window is not a claim that the number is fresher — it is an admission
     * that this source is never fresh and is still worth reading.
     */
    val defaultStaleMillis: Long
        get() = if (kind == KIND_EXCHANGE) EXCHANGE_STALE_MS else DEFAULT_STALE_MS

    /**
     * Whether this quote should give way to [other]. Only matters between the broker and the
     * delayed exchange: the newer trade time wins, ties go to the broker, and when the times
     * cannot be compared the broker's stands while it is fresh.
     */
    fun yieldsTo(other: DeskPayload, nowMillis: Long): Boolean {
        if (isDelayed == other.isDelayed) return true
        val broker = if (isDelayed) other else this
        val exchange = if (isDelayed) this else other
        val brokerAt = broker.timestampMillis
        val exchangeAt = exchange.timestampMillis
        val brokerWins = if (brokerAt != null && exchangeAt != null && exchange.timeKnown) {
            brokerAt >= exchangeAt
        } else {
            !broker.isStale(nowMillis)
        }
        return (other === broker) == brokerWins
    }

    /** True when this came from the exchange rather than the broker. */
    val isDelayed: Boolean get() = kind == KIND_EXCHANGE

    companion object {
        const val KIND_QUOTE = "quote"

        /** Pulled from the exchange's public endpoint rather than read from the broker. */
        const val KIND_EXCHANGE = "nse"

        const val DEFAULT_STALE_MS = 5L * 60 * 1000

        /** Wide enough to survive the delay the exchange applies before publishing. */
        const val EXCHANGE_STALE_MS = 25L * 60 * 1000
    }
}
