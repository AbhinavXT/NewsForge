package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.ta.ChartBars
import com.abhinavxt.newsforge.core.ta.Confluence
import com.abhinavxt.newsforge.core.ta.Indicators
import com.abhinavxt.newsforge.core.ta.Timeframe
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone

/**
 * An alert on indicators rather than on price: "RSI crosses above 30", "MACD crosses
 * below its signal", or any [Formula] the reader writes.
 *
 * Fires when the formula *becomes* true: on a change from false to true between two
 * checks. A level like `rsi(14) > 70` would otherwise ring on every poll for as long as
 * it held. [repeat] alerts re-arm themselves when the formula turns false again; others
 * fire once and wait to be re-armed.
 */
data class IndicatorAlert(
    val id: String,
    val symbol: String,
    val label: String,
    val formula: String,
    val repeat: Boolean = true,
    val armed: Boolean = true,
    /** What the formula said at the last check; null before the first. */
    val lastHeld: Boolean? = null,
    val lastFiredMillis: Long? = null,
    /** The bar size it reads: [Timeframe.DAY] with the live price, or finished intraday bars. */
    val frame: Timeframe = Timeframe.DAY,
    /** The newest intraday bar already judged, so a late check still sees every bar once. */
    val lastBarMillis: Long? = null,
    /** The epoch day it passed over because the price history was corrected; see [IndicatorAlerts.skippedNote]. */
    val skippedDay: Long? = null,
)

/** One condition's two sides as they stood when an alert fired. */
data class AlertReading(val left: String, val leftValue: Double?, val op: String, val right: String, val rightValue: Double?)

data class IndicatorAlertHit(
    val alert: IndicatorAlert,
    val price: Double,
    val changePercent: Double?,
    val readings: List<AlertReading>,
    /** RSI, MACD and the like, for context whatever the alert was on. */
    val context: String,
    /** When the intraday bar that fired it ended; null for daily alerts. */
    val barEndMillis: Long? = null,
    /** That a bonus or the like falls today, or that nobody could check for one. */
    val note: String? = null,
)

object IndicatorAlerts {

    /** The close under a stop trailing three ATRs below the 22-day high. */
    const val TRAIL_LABEL = "Trailing stop hit"
    const val TRAIL_FORMULA = "close < trail(22)"

    /** Bar sizes an alert can read. */
    val FRAMES = listOf(Timeframe.DAY, Timeframe.M1, Timeframe.M5, Timeframe.M15, Timeframe.M30, Timeframe.H1)

    /** Ready-made alerts for the picker: a label and its formula. */
    val PRESETS: List<Pair<String, String>> = listOf(
        "RSI crosses above 30" to "rsi(14) crosses above 30",
        "RSI crosses below 70" to "rsi(14) crosses below 70",
        "RSI above 70 (overbought)" to "rsi(14) > 70",
        "RSI below 30 (oversold)" to "rsi(14) < 30",
        "MACD crosses above signal" to "macd crosses above signal",
        "MACD crosses below signal" to "macd crosses below signal",
        "MACD crosses above zero" to "macd crosses above 0",
        "Price crosses above 20 EMA" to "close crosses above ema(20)",
        "Price crosses below 20 EMA" to "close crosses below ema(20)",
        "Price crosses above 50 SMA" to "close crosses above sma(50)",
        "Price crosses below 50 SMA" to "close crosses below sma(50)",
        "Price crosses above 200 SMA" to "close crosses above sma(200)",
        "Price crosses below 200 SMA" to "close crosses below sma(200)",
        "Golden cross (50 over 200)" to "sma(50) crosses above sma(200)",
        "Death cross (50 under 200)" to "sma(50) crosses below sma(200)",
        "20-day high breakout" to "close crosses above high(20)",
        "20-day low breakdown" to "close crosses below low(20)",
        "Above upper Bollinger band" to "close crosses above bbupper(20)",
        "Below lower Bollinger band" to "close crosses below bblower(20)",
        "Volume 2× average" to "volratio(20) > 2",
        "MFI below 20" to "mfi(14) < 20",
        "Within 2% of 52-week high" to "from52h > -2",
        TRAIL_LABEL to TRAIL_FORMULA,
        "Supertrend turns up" to "close crosses above supertrend(10)",
        "Supertrend turns down" to "close crosses below supertrend(10)",
        "A trend is forming (ADX over 25)" to "adx(14) crosses above 25",
        "All timeframes turn up" to "agree >= 60",
        "All timeframes turn down" to "agree <= -60",
    )

    /** Alerts on the average price paid since this stock's own last turn: its lowest and highest day in [ANCHOR_DAYS] sessions. */
    fun anchored(daily: List<Candle>): List<Pair<String, String>> {
        val recent = daily.takeLast(ANCHOR_DAYS)
        if (recent.size < 5) return emptyList()
        fun date(bar: Candle) = Instant.ofEpochMilli(bar.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate()
        fun code(bar: Candle) = date(bar).let { it.year * 10_000 + it.monthValue * 100 + it.dayOfMonth }
        fun name(bar: Candle) = ANCHOR_DAY.format(date(bar))
        val low = recent.minBy { it.low }
        val high = recent.maxBy { it.high }
        return listOf(
            "Below the average since the ${name(low)} low" to "close crosses below avwap(${code(low)})",
            "Above the average since the ${name(high)} high" to "close crosses above avwap(${code(high)})",
        )
    }

    /** The timeframe agreement, as a fact for a daily formula; empty until there is more than one frame to compare. */
    fun agreement(fiveMinute: List<Candle>, daily: List<Candle>): Map<Formula.Fact, Double> =
        Confluence.of(fiveMinute, daily)?.takeIf { it.frames.size > 1 }?.let { mapOf(Formula.Fact.AGREE to it.percent) }.orEmpty()

    /** Whether [formula] reads the timeframe agreement, and so needs five-minute bars beside the daily ones. */
    fun needsAgreement(formula: String): Boolean = Formula.Fact.AGREE in (Formula.parse(formula) as? Formula.Parsed.Ok)?.query?.facts.orEmpty()

    /**
     * Daily bars with today's live quote folded in: written over today's bar when the
     * store already has one, added as a new bar when it does not. Indicators then read the
     * price now, the way a chart with a live last bar does.
     */
    fun withLive(bars: List<Candle>, quote: DeskPayload?, nowMillis: Long): List<Candle> {
        val ltp = quote?.ltp?.takeIf { it > 0 } ?: return bars
        val stamp = quote.timestampMillis ?: nowMillis
        if (nowMillis - stamp > MAX_QUOTE_AGE_MS) return bars
        val today = istDay(stamp)
        val last = bars.lastOrNull()
        val volume = quote.volume?.toDouble() ?: 0.0
        return if (last != null && istDay(last.openTimeMillis) == today) {
            bars.dropLast(1) + last.copy(
                close = ltp,
                high = maxOf(last.high, quote.dayHigh ?: ltp, ltp),
                low = minOf(last.low, quote.dayLow ?: ltp, ltp),
                volume = maxOf(last.volume, volume),
            )
        } else if (last == null || istDay(last.openTimeMillis) < today) {
            bars + Candle(
                openTimeMillis = stamp,
                open = quote.dayOpen ?: ltp,
                high = maxOf(quote.dayHigh ?: ltp, ltp),
                low = minOf(quote.dayLow ?: ltp, ltp),
                close = ltp,
                volume = volume,
            )
        } else {
            bars
        }
    }

    /** Why [query] cannot be an alert on [frame] bars, or null when it can. */
    fun problem(query: Formula.Query, frame: Timeframe): String? {
        if ((query.facts - Formula.Fact.AGREE).isNotEmpty()) return "Company facts work in scans, not in price alerts"
        if (query.readsPage) return "Company figures are known for today only, so they work in scans, not in price alerts"
        if (query.uses(Formula.Series.DELIVERY)) return "Delivery comes from NSE's daily files, which only scans read, not price alerts"
        if (query.uses(Formula.Series.BETA)) return "Beta needs the Nifty's prices, which price alerts do not read; use it in a scan"
        if (frame == Timeframe.DAY) return null
        if (query.facts.isNotEmpty()) return "“agree” compares the bar sizes itself; pick Daily"
        val values = query.operands.filterIsInstance<Formula.Operand.Of>()
        if (values.any { it.frame != Timeframe.DAY || it.series in DAILY_ONLY }) {
            return "Weekly, monthly, 52-week, volatility and since-a-date values need daily bars"
        }
        // The phone keeps a month of five-minute bars and three days, so at least one session, of one-minute ones.
        val kept = (if (frame.source == CandleInterval.MINUTE) 1 else KEPT_SESSIONS) * ((SESSION_MINUTES + frame.minutes - 1) / frame.minutes)
        return if (Formula.minBars(query.root) > kept) "Too long for ${frame.label} bars: the phone keeps about $kept of them" else null
    }

    /**
     * Stored intraday bars merged to [frame], without one that may still change. A bar is final
     * once a later bar has arrived, since a stored bar can be a copy taken while it formed;
     * after [SETTLE_MS] it is taken as it is, for the day's last bar and thinly traded shares.
     */
    fun finishedBars(fiveMinute: List<Candle>, frame: Timeframe, nowMillis: Long): List<Candle> {
        val newest = fiveMinute.lastOrNull()?.openTimeMillis ?: return emptyList()
        return ChartBars.resample(fiveMinute, frame).dropLastWhile {
            val end = ChartBars.endMillis(it, frame)
            newest < end && nowMillis < end + SETTLE_MS
        }
    }

    /** Whether [formula] holds on the newest bar; null when it cannot be read or judged, or only [breaks] keep it from being known. */
    fun holds(formula: String, bars: List<Candle>, facts: Map<Formula.Fact, Double> = emptyMap(), breaks: Set<Int> = emptySet()): Boolean? {
        val query = (Formula.parse(formula) as? Formula.Parsed.Ok)?.query ?: return null
        if (bars.size < Formula.minBars(query.root)) return null
        // Not known yet is not false: an alert that took it so would ring when the bars arrive.
        if (Formula.Fact.AGREE in query.facts && Formula.Fact.AGREE !in facts) return null
        val input = ScanInput(bars, facts, breaks)
        return told(query, input, input.size - 1)
    }

    /** Null when only a bonus or the like keeps [query] from being known: that is no "no", from which the next "yes" would ring. */
    private fun told(query: Formula.Query, input: ScanInput, i: Int): Boolean? =
        Formula.judge(query, input, i) ?: if (input.breaks.isNotEmpty() && Formula.judge(query, input.unguarded, i) != null) null else false

    /**
     * [alert] after its stock's daily [bars] were put on another scale: where it stood is that of the sessions
     * before [today] on those, so that only today can ring it; null, to be told anew without ringing, where
     * that cannot be said, which is noted for the reader. One that rang today keeps its answer.
     */
    fun rebased(alert: IndicatorAlert, bars: List<Candle>, events: EventLookup?, today: java.time.LocalDate): IndicatorAlert {
        if (!alert.armed || alert.frame != Timeframe.DAY || alert.lastHeld == null) return alert
        if (alert.lastFiredMillis?.let { istDay(it) >= today.toEpochDay() } == true) return alert
        val before = bars.filter { istDay(it.openTimeMillis) < today.toEpochDay() }
        val held = holds(alert.formula, before, emptyMap(), EventGaps.of(alert.symbol, before, events).known.keys)
        return alert.copy(lastHeld = held, skippedDay = if (held == null) today.toEpochDay() else alert.skippedDay)
    }

    /** What the alert's row says of the check it passed over; null when there was none. */
    fun skippedNote(alert: IndicatorAlert): String? = alert.skippedDay?.let {
        "Not checked on ${ANCHOR_DAY.format(java.time.LocalDate.ofEpochDay(it))}: the price history was corrected for a split or bonus."
    }

    /**
     * The check: each armed alert against its bars. Returns the alerts as they should be
     * stored after it, and the ones that fired.
     */
    fun check(
        alerts: List<IndicatorAlert>,
        bars: Map<String, List<Candle>>,
        quotes: Map<String, DeskPayload>,
        nowMillis: Long,
        /** Five-minute bars by symbol, for alerts on intraday bars and on the timeframes' agreement. */
        fiveMinute: Map<String, List<Candle>> = emptyMap(),
        minute: Map<String, List<Candle>> = emptyMap(),
        /** The market's ex-dates; null when there is no list. */
        events: EventLookup? = null,
    ): Pair<List<IndicatorAlert>, List<IndicatorAlertHit>> {
        val hits = ArrayList<IndicatorAlertHit>()
        val next = alerts.map { alert ->
            if (!alert.armed) return@map alert
            if (alert.frame != Timeframe.DAY) {
                val (after, hit) = checkIntraday(alert, finishedBars((if (alert.frame.source == CandleInterval.MINUTE) minute else fiveMinute)[alert.symbol].orEmpty(), alert.frame, nowMillis), quotes[alert.symbol], nowMillis, events)
                hit?.let { hits += it }
                return@map after
            }
            val own = bars[alert.symbol] ?: return@map alert
            val quote = quotes[alert.symbol]
            val series = withLive(own, quote, nowMillis)
            // Without a bar for today the formula would be judged on an older session, turn
            // false overnight and ring again in the morning for the same event.
            if (series.isEmpty() || istDay(series.last().openTimeMillis) < istDay(nowMillis)) return@map alert
            val facts = if (needsAgreement(alert.formula)) agreement(fiveMinute[alert.symbol].orEmpty(), series) else emptyMap()
            val gaps = EventGaps.of(alert.symbol, series, events)
            val now = holds(alert.formula, series, facts, gaps.known.keys)
                // Hidden by a bonus: where it stood is kept, and one never judged starts from "no".
                ?: return@map if (alert.lastHeld == null && holds(alert.formula, series, facts) != null) alert.copy(lastHeld = false) else alert
            // The check that only sets where it stands is the one passed over, and dates the note; the note
            // stays for that day, and goes with the first judgement of a later one.
            val today = istDay(nowMillis)
            val skipped = alert.skippedDay?.let { if (alert.lastHeld == null) today else it.takeIf { day -> day >= today } }
            val rising = now && alert.lastHeld == false
            if (!rising) return@map alert.copy(lastHeld = now, skippedDay = skipped)
            hits += hit(alert, ScanInput(series, facts, gaps.known.keys), series.size - 1, quote, gaps, events)
            alert.copy(lastHeld = true, lastFiredMillis = nowMillis, armed = alert.repeat, skippedDay = null)
        }
        return next to hits
    }

    /** Every bar finished since the last check, in order, so a cross between two checks is not missed. */
    private fun checkIntraday(alert: IndicatorAlert, bars: List<Candle>, quote: DeskPayload?, nowMillis: Long, events: EventLookup?): Pair<IndicatorAlert, IndicatorAlertHit?> {
        val query = (Formula.parse(alert.formula) as? Formula.Parsed.Ok)?.query ?: return alert to null
        val since = alert.lastBarMillis
        val from = maxOf(
            // Never judged before: the newest bar only sets where it stands.
            if (since == null) bars.lastIndex else bars.indexOfFirst { it.openTimeMillis > since }.takeIf { it >= 0 } ?: return alert to null,
            Formula.minBars(query.root) - 1,
        )
        if (from !in bars.indices) return alert to null
        val gaps = EventGaps.of(alert.symbol, bars, events)
        val input = ScanInput(bars, breaks = gaps.known.keys)
        var held = alert.lastHeld
        var fired: Int? = null
        for (i in from..bars.lastIndex) {
            val now = told(query, input, i) ?: held ?: false
            // Yesterday's news is not worth ringing for today.
            if (now && held == false && istDay(bars[i].openTimeMillis) == istDay(nowMillis)) fired = i
            held = now
            if (fired != null && !alert.repeat) break
        }
        val after = alert.copy(lastHeld = held, lastBarMillis = bars.last().openTimeMillis)
        val i = fired ?: return after to null
        return after.copy(lastFiredMillis = nowMillis, armed = alert.repeat) to hit(alert.copy(lastFiredMillis = nowMillis), input, i, quote, gaps, events)
    }

    private fun hit(alert: IndicatorAlert, input: ScanInput, i: Int, quote: DeskPayload?, gaps: EventGaps, events: EventLookup?): IndicatorAlertHit {
        val daily = alert.frame == Timeframe.DAY
        val conditions = (Formula.parse(alert.formula) as? Formula.Parsed.Ok)?.conditions.orEmpty()
        val readings = conditions.map { c ->
            AlertReading(
                left = Formula.format(c.left),
                leftValue = Formula.value(c.left, input, i),
                op = c.op.text,
                right = Formula.format(c.right),
                rightValue = Formula.value(c.right, input, i),
            )
        }
        val doubtful = gaps.doubtful.isNotEmpty() &&
            (i in gaps.doubtful || holds(alert.formula, input.candles.subList(0, i + 1), input.facts, input.breaks + gaps.doubtful) != true)
        return IndicatorAlertHit(
            alert = alert,
            price = input.close(i),
            changePercent = quote?.changePercent ?: if (daily) input.changePercent(i) else null,
            readings = readings,
            context = context(input.candles.subList(0, i + 1)),
            barEndMillis = if (daily) null else ChartBars.endMillis(input.candles[i], alert.frame),
            note = EventGaps.exDateNote(alert.symbol, Instant.ofEpochMilli(input.candles[i].openTimeMillis).atZone(MarketClock.ZONE).toLocalDate(), events)
                ?: "This move was ${EventGaps.UNCHECKED}.".takeIf { doubtful },
        )
    }

    /** "RSI 62.4 · MACD above signal · 3.1% over 20 EMA · vol 1.8×" for the bars given. */
    fun context(series: List<Candle>): String {
        if (series.size < 2) return ""
        val input = ScanInput(series)
        val i = input.size - 1
        val parts = ArrayList<String>()
        input.rsi.getOrNull(i)?.let { parts += "RSI ${one(it)}" }
        val m = input.macd.line.getOrNull(i)
        val s = input.macd.signal.getOrNull(i)
        if (m != null && s != null) parts += "MACD ${if (m >= s) "above" else "below"} signal"
        Indicators.ema(input.closes, 20).getOrNull(i)?.takeIf { it > 0 }?.let { e ->
            val d = (input.close(i) - e) / e * 100
            parts += "${one(kotlin.math.abs(d))}% ${if (d >= 0) "over" else "under"} 20 EMA"
        }
        input.series(Formula.Series.VOL_RATIO, 20).getOrNull(i)?.let { parts += "vol ${one(it)}×" }
        return parts.joinToString(" · ")
    }

    fun headline(hit: IndicatorAlertHit): String = "${hit.alert.symbol}: ${hit.alert.label}" + if (hit.alert.frame == Timeframe.DAY) "" else " (${hit.alert.frame.label})"

    fun detail(hit: IndicatorAlertHit): String = buildString {
        append("₹").append(String.format(Locale.US, "%,.2f", hit.price))
        hit.changePercent?.let { append(" (").append(if (it >= 0) "+" else "−").append(one(kotlin.math.abs(it))).append("%)") }
        hit.barEndMillis?.let { append(" · ${hit.alert.frame.label} bar to ").append(BAR_TIME.format(Instant.ofEpochMilli(it))) }
        for (r in hit.readings) {
            append("\n").append(r.left)
            r.leftValue?.let { append(" ").append(value(it)) }
            append(" ").append(r.op).append(" ").append(r.right)
            if (r.rightValue != null && r.right.toDoubleOrNull() == null) append(" ").append(value(r.rightValue))
        }
        hit.note?.let { append("\n").append(it) }
        if (hit.context.isNotEmpty()) append("\n").append(hit.context)
    }

    private fun one(v: Double) = String.format(Locale.US, "%.1f", v)

    private fun value(v: Double) = if (kotlin.math.abs(v) >= 100) String.format(Locale.US, "%,.1f", v) else String.format(Locale.US, "%.2f", v)

    // ---- storage: one alert per line, tab-separated ----

    fun encode(alerts: List<IndicatorAlert>): String = alerts.joinToString("\n") { a ->
        listOf(
            a.id, a.symbol, a.label.replace('\t', ' ').replace('\n', ' '), a.formula.replace('\t', ' ').replace('\n', ' '),
            a.repeat.toString(), a.armed.toString(), a.lastHeld?.toString().orEmpty(), a.lastFiredMillis?.toString().orEmpty(),
            a.frame.name, a.lastBarMillis?.toString().orEmpty(), a.skippedDay?.toString().orEmpty(),
        ).joinToString("\t")
    }

    fun decode(raw: String?): List<IndicatorAlert> = raw.orEmpty().lineSequence().mapNotNull { line ->
        val p = line.split('\t')
        if (p.size < 6 || p[0].isBlank() || p[1].isBlank() || p[3].isBlank()) return@mapNotNull null
        IndicatorAlert(
            id = p[0], symbol = SymbolRenames.current(p[1]), label = p[2].ifBlank { p[3] }, formula = p[3],
            repeat = p[4] == "true", armed = p[5] == "true",
            lastHeld = p.getOrNull(6)?.toBooleanStrictOrNull(),
            lastFiredMillis = p.getOrNull(7)?.toLongOrNull(),
            frame = Timeframe.entries.firstOrNull { it.name == p.getOrNull(8) } ?: Timeframe.DAY,
            lastBarMillis = p.getOrNull(9)?.toLongOrNull(),
            skippedDay = p.getOrNull(10)?.toLongOrNull(),
        )
    }.toList()

    private const val SETTLE_MS = 10L * 60 * 1000
    private const val KEPT_SESSIONS = 20
    private const val ANCHOR_DAYS = 60
    private val ANCHOR_DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val DAILY_ONLY = setOf(Formula.Series.FROM_HIGH, Formula.Series.FROM_LOW, Formula.Series.AVWAP, Formula.Series.VOLATILITY)
    private const val SESSION_MINUTES = 375
    private val BAR_TIME = DateTimeFormatter.ofPattern("HH:mm").withZone(MarketClock.ZONE)
    private const val MAX_QUOTE_AGE_MS = 30L * 60 * 1000
    private val IST: TimeZone = TimeZone.getTimeZone("Asia/Kolkata")
    private fun istDay(millis: Long): Long = (millis + IST.getOffset(millis)) / 86_400_000L
}
