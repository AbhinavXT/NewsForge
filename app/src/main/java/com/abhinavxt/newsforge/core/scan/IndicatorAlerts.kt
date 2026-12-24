package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.ta.Indicators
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
)

object IndicatorAlerts {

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
    )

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

    /** Whether [formula] holds on the newest bar; null when it cannot be read or judged. */
    fun holds(formula: String, bars: List<Candle>): Boolean? {
        val conditions = (Formula.parse(formula) as? Formula.Parsed.Ok)?.conditions ?: return null
        if (bars.size < Formula.minBars(conditions)) return null
        val input = ScanInput(bars)
        return Formula.holds(conditions, input, input.size - 1)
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
    ): Pair<List<IndicatorAlert>, List<IndicatorAlertHit>> {
        val hits = ArrayList<IndicatorAlertHit>()
        val next = alerts.map { alert ->
            if (!alert.armed) return@map alert
            val own = bars[alert.symbol] ?: return@map alert
            val quote = quotes[alert.symbol]
            val series = withLive(own, quote, nowMillis)
            // Without a bar for today the formula would be judged on an older session, turn
            // false overnight and ring again in the morning for the same event.
            if (series.isEmpty() || istDay(series.last().openTimeMillis) < istDay(nowMillis)) return@map alert
            val now = holds(alert.formula, series) ?: return@map alert
            val rising = now && alert.lastHeld == false
            if (!rising) return@map alert.copy(lastHeld = now)
            hits += hit(alert, series, quote)
            alert.copy(lastHeld = true, lastFiredMillis = nowMillis, armed = alert.repeat)
        }
        return next to hits
    }

    private fun hit(alert: IndicatorAlert, series: List<Candle>, quote: DeskPayload?): IndicatorAlertHit {
        val input = ScanInput(series)
        val i = input.size - 1
        val conditions = (Formula.parse(alert.formula) as? Formula.Parsed.Ok)?.conditions.orEmpty()
        val readings = conditions.map { c ->
            AlertReading(
                left = Formula.format(listOf(c)).substringBefore(" ${c.op.text} "),
                leftValue = Formula.value(c.left, input, i),
                op = c.op.text,
                right = Formula.format(listOf(c)).substringAfter(" ${c.op.text} "),
                rightValue = Formula.value(c.right, input, i),
            )
        }
        val price = series.last().close
        return IndicatorAlertHit(
            alert = alert,
            price = price,
            changePercent = quote?.changePercent ?: input.changePercent(i),
            readings = readings,
            context = context(series),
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

    fun headline(hit: IndicatorAlertHit): String = "${hit.alert.symbol}: ${hit.alert.label}"

    fun detail(hit: IndicatorAlertHit): String = buildString {
        append("₹").append(String.format(Locale.US, "%,.2f", hit.price))
        hit.changePercent?.let { append(" (").append(if (it >= 0) "+" else "−").append(one(kotlin.math.abs(it))).append("%)") }
        for (r in hit.readings) {
            append("\n").append(r.left)
            r.leftValue?.let { append(" ").append(value(it)) }
            append(" ").append(r.op).append(" ").append(r.right)
            if (r.rightValue != null && r.right.toDoubleOrNull() == null) append(" ").append(value(r.rightValue))
        }
        if (hit.context.isNotEmpty()) append("\n").append(hit.context)
    }

    private fun one(v: Double) = String.format(Locale.US, "%.1f", v)

    private fun value(v: Double) = if (kotlin.math.abs(v) >= 100) String.format(Locale.US, "%,.1f", v) else String.format(Locale.US, "%.2f", v)

    // ---- storage: one alert per line, tab-separated ----

    fun encode(alerts: List<IndicatorAlert>): String = alerts.joinToString("\n") { a ->
        listOf(
            a.id, a.symbol, a.label.replace('\t', ' ').replace('\n', ' '), a.formula.replace('\t', ' ').replace('\n', ' '),
            a.repeat.toString(), a.armed.toString(), a.lastHeld?.toString().orEmpty(), a.lastFiredMillis?.toString().orEmpty(),
        ).joinToString("\t")
    }

    fun decode(raw: String?): List<IndicatorAlert> = raw.orEmpty().lineSequence().mapNotNull { line ->
        val p = line.split('\t')
        if (p.size < 6 || p[0].isBlank() || p[1].isBlank() || p[3].isBlank()) return@mapNotNull null
        IndicatorAlert(
            id = p[0], symbol = p[1], label = p[2].ifBlank { p[3] }, formula = p[3],
            repeat = p[4] == "true", armed = p[5] == "true",
            lastHeld = p.getOrNull(6)?.toBooleanStrictOrNull(),
            lastFiredMillis = p.getOrNull(7)?.toLongOrNull(),
        )
    }.toList()

    private const val MAX_QUOTE_AGE_MS = 30L * 60 * 1000
    private val IST: TimeZone = TimeZone.getTimeZone("Asia/Kolkata")
    private fun istDay(millis: Long): Long = (millis + IST.getOffset(millis)) / 86_400_000L
}
