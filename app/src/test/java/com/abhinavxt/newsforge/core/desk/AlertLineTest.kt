package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.quote.PriceAlertKind
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.IndicatorAlerts
import com.abhinavxt.newsforge.core.ta.Timeframe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlertLineTest {

    private fun parse(typed: String) = AlertLine.parse(typed.split(" ").filter { it.isNotEmpty() })

    private fun price(typed: String, kind: PriceAlertKind, at: Double) = assertEquals(typed, AlertAsk.Price(kind, at), parse(typed))

    private fun formula(typed: String, expected: String) {
        val ask = parse(typed) as AlertAsk.Indicator
        assertEquals(typed, expected, ask.formula)
        assertTrue(typed, Formula.parse(ask.formula) is Formula.Parsed.Ok)
    }

    @Test
    fun `price forms`() {
        price("> 410", PriceAlertKind.ABOVE, 410.0)
        price(">410", PriceAlertKind.ABOVE, 410.0)
        price("above ₹4,500", PriceAlertKind.ABOVE, 4500.0)
        price("< 395", PriceAlertKind.BELOW, 395.0)
        price("below 395.5", PriceAlertKind.BELOW, 395.5)
        price("2%", PriceAlertKind.MOVE, 2.0)
        price("open 2%", PriceAlertKind.FROM_OPEN, 2.0)
        price("vol 3x", PriceAlertKind.VOLUME, 3.0)
        assertEquals(AlertAsk.Vwap(true), parse("vwap up"))
        assertEquals(AlertAsk.Vwap(false), parse("VWAP down"))
        assertEquals(AlertAsk.Vwap(null), parse("vwap"))
        assertEquals(AlertAsk.Level(true), parse("pdh"))
        assertEquals(AlertAsk.Level(false), parse("pdl"))
        assertTrue(parse("> 0") is AlertAsk.Bad)
    }

    @Test
    fun `price by name`() {
        price("price < 699", PriceAlertKind.BELOW, 699.0)
        price("price<699", PriceAlertKind.BELOW, 699.0)
        price("price > ₹1,699", PriceAlertKind.ABOVE, 1699.0)
        price("Price below 699", PriceAlertKind.BELOW, 699.0)
        formula("price < 699 5m", "price < 699")
        formula("price < ₹1,699 repeat", "price < ₹1,699")
        formula("price < 699 and rsi(14) < 30", "price < 699 and rsi(14) < 30")
        assertEquals(AlertAsk.Bad("Price alerts ring once and have no timeframe."), parse("< 699 5m"))
    }

    @Test
    fun `indicator forms`() {
        formula("rsi > 70", "rsi(14) > 70")
        formula("rsi<30", "rsi(14) < 30")
        formula("ema20", "close crosses above ema(20)")
        formula("sma50 down", "close crosses below sma(50)")
        formula("ema20x50", "ema(20) crosses above ema(50)")
        formula("ema20x50 down", "ema(20) crosses below ema(50)")
        formula("macd", "macd crosses above signal")
        formula("macd down", "macd crosses below signal")
        formula("supertrend up", "close crosses above supertrend(10)")
        formula("supertrend down", "close crosses below supertrend(10)")
        formula("bb", "close crosses above bbupper(20)")
        formula("bb down", "close crosses below bblower(20)")
        formula("adx 25", "adx(14) crosses above 25")
        formula("conf > 60", "agree >= 60")
        formula("conf < -60", "agree <= -60")
        formula("trail", IndicatorAlerts.TRAIL_FORMULA)
        formula("close > ema(20) and volratio(20) > 2", "close > ema(20) and volratio(20) > 2")
        assertEquals("MACD crosses above signal", (parse("macd") as AlertAsk.Indicator).label)
    }

    @Test
    fun `timeframe and repeat come off the end`() {
        val ask = parse("rsi > 70 15m repeat") as AlertAsk.Indicator
        assertEquals(Timeframe.M15, ask.frame)
        assertTrue(ask.repeat)
        assertEquals("rsi(14) > 70", ask.formula)
        val plain = parse("rsi > 70") as AlertAsk.Indicator
        assertEquals(Timeframe.DAY, plain.frame)
        assertEquals(false, plain.repeat)
    }

    @Test
    fun `what is refused`() {
        assertEquals(AlertAsk.OpeningRange, parse("orb"))
        assertEquals(
            AlertAsk.Bad("A trailing alert follows the price by itself; it takes no entry or stop."),
            parse("trail long entry=412 sl=404"),
        )
        val ringsOnce = AlertAsk.Bad("Price alerts ring once and have no timeframe.")
        assertEquals(ringsOnce, parse("> 410 15m"))
        assertEquals(ringsOnce, parse("pdh repeat"))
        assertTrue(parse("") is AlertAsk.Bad)
        assertTrue(parse("15m") is AlertAsk.Bad)
    }

    @Test
    fun `nothing is doubled, guessed or defaulted`() {
        assertTrue(parse("rsi > 70 15m 1h") is AlertAsk.Bad)
        assertTrue(parse("rsi > 70 repeat repeat") is AlertAsk.Bad)
        assertTrue(parse("> 410,5") is AlertAsk.Bad)
        price("> 1,23,456.5", PriceAlertKind.ABOVE, 123456.5)
        price("> 1,234,567", PriceAlertKind.ABOVE, 1234567.0)
        for (long in listOf("ema300", "ema99999999999", "ema20x500", "close > sma(99999999999)", "rsi(251) > 70")) {
            assertEquals(long, AlertAsk.Bad("An indicator length can be at most 250."), parse(long))
        }
        formula("close crosses above avwap(20260115)", "close crosses above avwap(20260115)")
    }
}
