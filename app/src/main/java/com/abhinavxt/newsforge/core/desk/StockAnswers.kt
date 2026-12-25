package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.assist.AskContext
import com.abhinavxt.newsforge.core.kite.Kite
import com.abhinavxt.newsforge.core.plan.JournalEntry
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.PriceAlerts
import com.abhinavxt.newsforge.core.quote.PriceSummaries
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.scan.DaySwings
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.IndicatorAlerts
import com.abhinavxt.newsforge.core.scan.Intraday
import com.abhinavxt.newsforge.core.scan.ScanInput
import com.abhinavxt.newsforge.core.ta.Confluence
import com.abhinavxt.newsforge.core.ta.Range
import com.abhinavxt.newsforge.core.ta.Studies
import com.abhinavxt.newsforge.core.ta.Timeframe
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** A price and where it came from, as the answers state it. */
data class Seen(val last: Double, val source: String, val atMillis: Long?, val timeKnown: Boolean = true)

/** What `price`, `levels`, `ind`, `conf`, `chart` and `exit` say. */
object StockAnswers {

    private const val NEEDED_BARS = 35
    private const val TRAIL_BARS = 45
    private const val TRADES_SHOWN = 6
    private const val DAY_MS = 24L * 60 * 60 * 1000

    private val DATE = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH).withZone(MarketClock.ZONE)
    private val TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH).withZone(MarketClock.ZONE)

    private fun rupees(v: Double) = PriceAlerts.rupees(v)
    private fun date(millis: Long) = DATE.format(Instant.ofEpochMilli(millis))
    private fun day(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()
    private fun startOfDay(millis: Long) = day(millis).atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli()
    private fun two(v: Double) = String.format(Locale.US, "%.2f", v)
    private fun one(v: Double) = String.format(Locale.US, "%.1f", v)
    private fun side(price: Double, level: Double) = if (price > level) "above" else if (price < level) "below" else "at"

    private fun answer(symbol: String, lines: List<String>, chart: Boolean = false) =
        DeskAnswer(lines.joinToString("\n"), listOf(symbol), symbol.takeIf { chart })

    /** "NSE, 11:42" today, "NSE, 24 Dec 15:30" before that, "last close, 24 Dec". */
    fun stamp(seen: Seen, now: Long): String {
        val at = seen.atMillis ?: return seen.source
        if (seen.source == "last close") return "${seen.source}, ${date(at)}"
        return "${seen.source}, ${if (seen.timeKnown) "" else "fetched "}${time(at, now)}"
    }

    /** "11:42" today, "24 Dec 15:30" before that. */
    fun time(at: Long, now: Long): String {
        val time = TIME.format(Instant.ofEpochMilli(at))
        return if (day(at) == day(now)) time else "${date(at)} $time"
    }

    /** [bars] up to the last finished session, so a half-formed day is never read as one. */
    fun finished(bars: List<Candle>, now: Long): List<Candle> =
        bars.filter { MarketClock.isFinalDaily(it.openTimeMillis, now) }

    /** Whether a session that had finished by [at] is absent from the end of [bars]. */
    private fun behind(bars: List<Candle>, at: Long): Boolean =
        bars.isNotEmpty() && day(bars.last().openTimeMillis) < MarketClock.lastFinal(at).first

    /**
     * [quote] is null when [seen] is the last close, and [daily] must then hold final bars only.
     * A quote's gaps and the 52-week range are filled as the stock page fills them.
     */
    fun price(symbol: String, seen: Seen, quote: DeskPayload?, daily: List<Candle>, now: Long): DeskAnswer {
        val done = finished(daily, now)
        val bar = done.lastOrNull()
        val summary = quote?.let { PriceSummaries.of(it, sameSession(daily, it)) }
        val change = if (summary != null) summary.changePercent else {
            done.getOrNull(done.size - 2)?.close?.takeIf { it > 0 }?.let { (seen.last - it) / it * 100 }
        }
        val lines = mutableListOf(
            "$symbol ${rupees(seen.last)}${change?.let { ", " + AskContext.pct(it) }.orEmpty()} (${stamp(seen, now)})",
        )
        val low = if (summary != null) summary.low else bar?.low
        val high = if (summary != null) summary.high else bar?.high
        lines += if (low != null && high != null) "Day range ${rupees(low)} to ${rupees(high)}" else "Day range not known."
        if (quote != null) {
            lines += quote.vwap?.let { "VWAP ${rupees(it)}: price ${side(seen.last, it)} it" } ?: "VWAP not known."
            lines += quote.relativeVolume?.let { "Volume ${one(it)}× normal for this time of day" }
                ?: "Volume against normal not known."
        } else {
            val usual = DaySwings.averageVolume(done.dropLast(1))
            lines += if (bar != null && bar.volume > 0 && usual != null) {
                "Volume that day ${one(bar.volume / usual)}× its 20-day average"
            } else {
                "Volume against normal not known."
            }
        }
        yearLine(quote, daily, now)?.let { lines += it }
        return answer(symbol, lines)
    }

    /** The bars [quote]'s gaps may be filled from: none of another day, and no previous close across a hole. */
    private fun sameSession(daily: List<Candle>, quote: DeskPayload): List<Candle> {
        val at = quote.timestampMillis ?: return emptyList()
        val newest = daily.lastOrNull()?.takeIf { day(it.openTimeMillis) == day(at) } ?: return emptyList()
        return if (behind(daily.dropLast(1), startOfDay(at))) listOf(newest) else daily
    }

    private fun yearLine(quote: DeskPayload?, daily: List<Candle>, now: Long): String? {
        val stored = Range.over(daily, now)
        val oldest = daily.firstOrNull()?.openTimeMillis
        val yearHeld = oldest != null && oldest <= now - 350 * DAY_MS
        if (stored != null && yearHeld) return "52-week range ${rupees(stored.low)} to ${rupees(stored.high)}"
        val high = quote?.yearHigh
        val low = quote?.yearLow
        if (high != null && low != null && high > low) return "52-week range ${rupees(low)} to ${rupees(high)}"
        // Short history is named for what it is rather than passed off as a year.
        return stored?.let { "Range since ${date(oldest!!)} ${rupees(it.low)} to ${rupees(it.high)}" }
    }

    fun levels(symbol: String, daily: List<Candle>, five: List<Candle>, seen: Seen?, now: Long): DeskAnswer {
        val session = finished(daily, now).lastOrNull()
            ?: throw DeskProblem("No finished session for $symbol on the phone yet.")
        val p = Studies.pivots(session)
        val lines = mutableListOf<String>()
        lines += if (seen == null) "$symbol levels (no price to place among them)" else {
            val ladder = p.levels().map { (name, at) -> (if (name == "P") "pivot" else name) to at }
            val above = ladder.lastOrNull { it.second > seen.last }
            val below = ladder.firstOrNull { it.second <= seen.last }
            val where = when {
                above == null -> "above R3"
                below == null -> "below S3"
                else -> "between ${below.first} ${rupees(below.second)} and ${above.first} ${rupees(above.second)}"
            }
            "$symbol ${rupees(seen.last)} (${stamp(seen, now)}): $where"
        }
        lines += "R1 ${rupees(p.r1)} · R2 ${rupees(p.r2)} · R3 ${rupees(p.r3)}"
        val cpr = seen?.let {
            when {
                it.last > p.cpr.second -> ": price above it"
                it.last < p.cpr.first -> ": price below it"
                else -> ": price inside it"
            }
        }.orEmpty()
        lines += "Pivot ${rupees(p.pivot)} · CPR ${rupees(p.cpr.first)} to ${rupees(p.cpr.second)}$cpr"
        lines += "S1 ${rupees(p.s1)} · S2 ${rupees(p.s2)} · S3 ${rupees(p.s3)}"
        lines += "Session of ${date(session.openTimeMillis)}: high ${rupees(session.high)}, low ${rupees(session.low)}"
        if (behind(listOf(session), now)) {
            lines += "Nothing newer than that session is on the phone."
        }
        lines += openingRange(five, seen, now)
        return answer(symbol, lines)
    }

    private fun openingRange(five: List<Candle>, seen: Seen?, now: Long): String {
        val wanted = if (MarketClock.phase(now) == MarketPhase.OPEN) day(now) else day(MarketClock.lastCloseMillis(now))
        val bars = Intraday.session(five, wanted)
        // Bars that start late would give the range of some other quarter hour.
        val first = bars.firstOrNull()?.let { Instant.ofEpochMilli(it.openTimeMillis).atZone(MarketClock.ZONE).toLocalTime() }
        if (first == null || first >= MarketClock.OPEN_TIME.plusMinutes(Intraday.BAR_MINUTES.toLong())) {
            return "Opening range: no intraday bars."
        }
        val range = Intraday.openingRange(bars) ?: return "Opening range: no intraday bars."
        if (now < range.endMillis) return "Opening range: still forming."
        val where = seen?.takeIf { it.atMillis != null && day(it.atMillis) == wanted }?.let {
            when {
                it.last > range.high -> ": price above it"
                it.last < range.low -> ": price below it"
                else -> ": price inside it"
            }
        }.orEmpty()
        return "Opening range (${date(range.endMillis)}) ${rupees(range.low)} to ${rupees(range.high)}$where"
    }

    /** "1h", "day" and the like; null when it is none of the bar sizes read. */
    fun frame(word: String?): Timeframe? {
        val typed = word?.lowercase(Locale.ROOT) ?: return Timeframe.DAY
        if (typed == "day" || typed == "d") return Timeframe.DAY
        return IndicatorAlerts.FRAMES.firstOrNull { it.label.lowercase(Locale.ROOT) == typed }
    }

    /**
     * Finished daily bars with the live price laid on them, and what that leaves the newest bar as.
     * The price is left off where sessions before its day are missing: the averages would skip them.
     */
    fun dayBars(daily: List<Candle>, seen: Seen?, quote: DeskPayload?, now: Long): Pair<List<Candle>, String> {
        val done = finished(daily, now)
        val at = quote?.timestampMillis
        val hole = at != null && behind(done, startOfDay(at))
        val bars = if (hole) done else IndicatorAlerts.withLive(done, quote, now)
        val upTo = when {
            bars !== done && seen != null -> "with the price from ${stamp(seen, now)}"
            done.isEmpty() -> "no finished session"
            else -> "to the close of ${date(done.last().openTimeMillis)}" +
                if (hole || behind(done, now)) " (later sessions could not be read)" else ""
        }
        return bars to upTo
    }

    /** [upTo] says how recent [bars] are; [hint] is added when there are too few. */
    fun indicators(symbol: String, frame: Timeframe, bars: List<Candle>, upTo: String, hint: String = ""): DeskAnswer {
        val name = if (frame == Timeframe.DAY) "daily" else frame.label
        if (bars.size < NEEDED_BARS) {
            val kind = if (frame == Timeframe.DAY) name else "finished $name"
            throw DeskProblem("Only ${bars.size} $kind bars for $symbol; $NEEDED_BARS are needed.$hint")
        }
        val input = ScanInput(bars)
        val last = input.size - 1
        fun value(series: Formula.Series, period: Int? = series.defaultPeriod) =
            Formula.value(Formula.Operand.Of(series, period), input, last)
        val close = input.close(last)
        fun average(label: String, series: Formula.Series, period: Int) = value(series, period)
            ?.let { "$label ${rupees(it)} (close ${side(close, it)})" } ?: "$label: needs $period bars"

        val lines = mutableListOf("$symbol $name: close ${rupees(close)}, $upTo")
        lines += IndicatorAlerts.context(bars)
        val rsi = value(Formula.Series.RSI)
        val macd = value(Formula.Series.MACD)
        val signal = value(Formula.Series.MACD_SIGNAL)
        rsi?.let { lines += "RSI(14) ${one(it)}" }
        if (macd != null && signal != null) lines += "MACD ${two(macd)}, signal ${two(signal)}"
        lines += average("20 EMA", Formula.Series.EMA, 20)
        lines += average("50 SMA", Formula.Series.SMA, 50)
        lines += average("200 SMA", Formula.Series.SMA, 200)
        value(Formula.Series.SUPERTREND)?.let { lines += "Supertrend ${if (close >= it) "up" else "down"}, line ${rupees(it)}" }
        value(Formula.Series.ADX)?.let { lines += "ADX ${one(it)}: ${if (it >= 25) "trending" else "no strong trend"}" }
        value(Formula.Series.ATR)?.let { lines += "ATR ${rupees(it)}" }
        return answer(symbol, lines.filter { it.isNotEmpty() })
    }

    fun confluence(symbol: String, five: List<Candle>, daily: List<Candle>, upTo: String): DeskAnswer {
        val found = Confluence.of(five, daily) ?: throw DeskProblem("Not enough bars to compare timeframes for $symbol.")
        val lines = mutableListOf("$symbol: ${found.verdict} (${String.format(Locale.US, "%+.0f", found.percent)}%)")
        if (found.frames.size == 1) {
            val only = found.frames.single().frame
            lines += "Only the ${if (only == Timeframe.DAY) "daily" else only.label} bars were enough, so nothing is compared."
        }
        for (f in found.frames) {
            val way = if (f.score > 0.15) "up" else if (f.score < -0.15) "down" else "flat"
            val votes = listOfNotNull(
                f.up.takeIf { it.isNotEmpty() }?.let { "for: " + it.joinToString(", ") },
                f.down.takeIf { it.isNotEmpty() }?.let { "against: " + it.joinToString(", ") },
            ).joinToString("; ")
            lines += "${f.frame.label} $way${f.adx?.let { ", ADX " + String.format(Locale.US, "%.0f", it) }.orEmpty()} ($votes)"
        }
        val intraday = five.lastOrNull()?.let { "; newest five-minute bar ${date(it.openTimeMillis)} ${TIME.format(Instant.ofEpochMilli(it.openTimeMillis))}" }
            ?: "; no five-minute bars"
        lines += "Daily $upTo$intraday."
        return answer(symbol, lines)
    }

    fun chart(symbol: String, seen: Seen?, now: Long): DeskAnswer = answer(
        symbol,
        listOf(seen?.let { "$symbol ${rupees(it.last)} (${stamp(it, now)})" } ?: "$symbol: no price on the phone."),
        chart = true,
    )

    /** [journal] and [paper] are every trade in [symbol]; closed and waiting ones are left out here. */
    fun exit(symbol: String, daily: List<Candle>, seen: Seen, journal: List<JournalEntry>, paper: List<PaperTrade>, now: Long): DeskAnswer {
        val logged = journal.filter { it.open }
        val practice = paper.filter { it.open && !it.pending }
        val sides = logged.map { it.long } + practice.map { it.long }
        val shortOnly = sides.isNotEmpty() && sides.none { it }
        val trail = if (shortOnly) null else Kite.trailingStop(daily, seen.last)
        val at = "(${stamp(seen, now)})"
        val lines = mutableListOf<String>()
        when {
            shortOnly -> lines += "The trailing stop is for buys only. $symbol ${rupees(seen.last)} $at."
            trail != null -> {
                lines += if (trail.belowPercent < 0) {
                    "$symbol ${rupees(seen.last)} $at is below its trailing stop of ${rupees(trail.price)}."
                } else {
                    "$symbol trailing stop ${rupees(trail.price)}, ${one(trail.belowPercent)}% under ${rupees(seen.last)} $at."
                }
                val missed = if (behind(daily, now)) " Later sessions could not be read." else ""
                lines += "3 ATRs under the recent high, from daily bars to ${date(daily.last().openTimeMillis)}.$missed"
            }
            daily.size < TRAIL_BARS -> lines += "$symbol needs $TRAIL_BARS daily bars for a trailing stop; the phone has ${daily.size}."
            else -> lines += "The trailing stop for $symbol could not be worked out."
        }

        fun line(book: String, long: Boolean, quantity: Int, entry: Double, stop: Double?, r: Double?): String {
            val parts = mutableListOf("$book: ${if (long) "bought" else "short"} $quantity at ${rupees(entry)}")
            parts += stop?.let { "stop ${rupees(it)}" } ?: "no stop"
            r?.let { parts += "now ${if (it >= 0) "+" else "−"}${one(kotlin.math.abs(it))}R" }
            if (stop != null && (if (long) seen.last <= stop else seen.last >= stop)) parts += "price is past this stop"
            if (long && trail != null && stop != null && trail.price > stop) parts += "the trailing stop is higher"
            if (!long && !shortOnly) parts += "the trailing stop does not apply"
            return parts.joinToString(", ")
        }
        val trades = logged.map { line("Logged", it.long, it.quantity, it.entry, if (it.hasStop) it.stop else null, it.rAt(seen.last)) } +
            practice.map { line("Paper", it.long, it.quantity, it.entry, it.stop, it.rAt(seen.last)) }
        if (trades.isEmpty()) lines += "No open logged or paper trade in $symbol."
        lines += trades.take(TRADES_SHOWN)
        if (trades.size > TRADES_SHOWN) lines += "and ${trades.size - TRADES_SHOWN} more"
        if (trail != null) lines += "To be told when it is hit: `alert $symbol trail`."
        return answer(symbol, lines)
    }
}
