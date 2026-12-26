package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.quote.PriceAlertKind
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.IndicatorAlerts
import com.abhinavxt.newsforge.core.ta.Timeframe
import java.util.Locale

/** What the words after `alert SYM` ask for. */
sealed interface AlertAsk {
    data class Price(val kind: PriceAlertKind, val threshold: Double) : AlertAsk

    /** The last finished session's high, or its low. */
    data class Level(val high: Boolean) : AlertAsk

    /** A null [up] means the side the price is not on now. */
    data class Vwap(val up: Boolean?) : AlertAsk

    /** An empty [label] leaves the formula to name the alert. Not yet checked: the formula may not parse. */
    data class Indicator(val formula: String, val label: String, val frame: Timeframe, val repeat: Boolean) : AlertAsk

    data object OpeningRange : AlertAsk

    data class Bad(val message: String) : AlertAsk
}

object AlertLine {
    private val frames = mapOf(
        "1m" to Timeframe.M1, "5m" to Timeframe.M5, "15m" to Timeframe.M15,
        "30m" to Timeframe.M30, "1h" to Timeframe.H1, "day" to Timeframe.DAY,
    )

    private const val NUMBER = "₹?([\\d,]*\\.?\\d+)"
    /** A number in brackets after a name; avwap's is a date. */
    private val length = Regex("\\b(?!avwap\\b)[a-z][a-z0-9]*\\(\\s*(\\d+)\\s*\\)")
    private val level = Regex("(?:price *)?(>=?|above|<=?|below) *$NUMBER")
    /** With a timeframe or `repeat`, these words are a formula; a bare `< 699` is not one. */
    private val priceFormula = Regex("price *[<>].*")
    private val move = Regex("(open )?$NUMBER *%")
    private val volume = Regex("vol $NUMBER *[x×]")
    private val vwap = Regex("vwap( up| down)?")
    private val rsi = Regex("rsi *([<>]) *$NUMBER")
    private val cross = Regex("(ema|sma)(\\d+)(?:x(\\d+))?( up| down)?")
    private val preset = Regex("(macd|supertrend|bb)( up| down)?")
    private val adx = Regex("adx $NUMBER")
    private val agree = Regex("conf *([<>]) *(-?)$NUMBER")

    fun parse(words: List<String>): AlertAsk {
        var rest = words.map { it.lowercase(Locale.ROOT) }
        var frame: Timeframe? = null
        var repeat = false
        while (rest.isNotEmpty()) {
            val last = rest.last()
            if (last == "repeat") {
                if (repeat) return AlertAsk.Bad("`repeat` is written twice.")
                repeat = true
            } else {
                val named = frames[last] ?: break
                if (frame != null) return AlertAsk.Bad("Give one timeframe, not two.")
                frame = named
            }
            rest = rest.dropLast(1)
        }
        val text = rest.joinToString(" ")
        if (text.isEmpty()) return AlertAsk.Bad("On what condition?")
        if (text == "orb") return AlertAsk.OpeningRange
        if (rest.size > 1 && rest.first() == "trail") {
            return AlertAsk.Bad("A trailing alert follows the price by itself; it takes no entry or stop.")
        }
        val price = price(text)
        if (price != null) {
            if (frame == null && !repeat) return price
            if (price !is AlertAsk.Price || !priceFormula.matches(text)) return AlertAsk.Bad("Price alerts ring once and have no timeframe.")
        }
        val formula = formula(text)
        // Formula reads a length too big for an Int as no length at all, and uses the usual one.
        if (length.findAll(formula).any { (it.groupValues[1].toLongOrNull() ?: Long.MAX_VALUE) > Formula.MAX_PERIOD }) {
            return AlertAsk.Bad("An indicator length can be at most ${Formula.MAX_PERIOD}.")
        }
        val label = IndicatorAlerts.PRESETS.firstOrNull { it.second == formula }?.first.orEmpty()
        val on = frame ?: Timeframe.DAY
        return AlertAsk.Indicator(formula, if (on == Timeframe.DAY) label else label.replace("-day ", "-bar "), on, repeat)
    }

    private fun price(text: String): AlertAsk? {
        level.matchEntire(text)?.destructured?.let { (side, n) ->
            val up = side.startsWith(">") || side == "above"
            return priced(if (up) PriceAlertKind.ABOVE else PriceAlertKind.BELOW, n)
        }
        move.matchEntire(text)?.destructured?.let { (open, n) ->
            return priced(if (open.isEmpty()) PriceAlertKind.MOVE else PriceAlertKind.FROM_OPEN, n)
        }
        volume.matchEntire(text)?.destructured?.let { (n) -> return priced(PriceAlertKind.VOLUME, n) }
        vwap.matchEntire(text)?.destructured?.let { (side) ->
            return AlertAsk.Vwap(if (side.isEmpty()) null else side == " up")
        }
        return when (text) {
            "pdh" -> AlertAsk.Level(high = true)
            "pdl" -> AlertAsk.Level(high = false)
            else -> null
        }
    }

    private fun priced(kind: PriceAlertKind, typed: String): AlertAsk {
        val value = deskNumber(typed)?.takeIf { it > 0 }
        return value?.let { AlertAsk.Price(kind, it) } ?: AlertAsk.Bad("The figure must be a number above 0.")
    }

    /** The shorthands written out; anything else is taken as a formula. */
    private fun formula(text: String): String {
        if (text == "trail") return IndicatorAlerts.TRAIL_FORMULA
        rsi.matchEntire(text)?.destructured?.let { (op, n) -> return "rsi(14) $op $n" }
        cross.matchEntire(text)?.destructured?.let { (average, first, second, side) ->
            val way = if (side == " down") "below" else "above"
            return if (second.isEmpty()) "close crosses $way $average($first)" else "$average($first) crosses $way $average($second)"
        }
        preset.matchEntire(text)?.destructured?.let { (name, side) ->
            val down = side == " down"
            val way = if (down) "below" else "above"
            return when (name) {
                "macd" -> "macd crosses $way signal"
                "supertrend" -> "close crosses $way supertrend(10)"
                else -> "close crosses $way ${if (down) "bblower" else "bbupper"}(20)"
            }
        }
        adx.matchEntire(text)?.destructured?.let { (n) -> return "adx(14) crosses above $n" }
        agree.matchEntire(text)?.destructured?.let { (op, minus, n) -> return "agree $op= $minus$n" }
        return text
    }
}
