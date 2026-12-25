package com.abhinavxt.newsforge.core.ta

import com.abhinavxt.newsforge.core.quote.Candle

/** Whether the short and long time frames point the same way. */
data class Confluence(
    /** -100 all down to +100 all up; slower frames weigh more. */
    val percent: Double,
    val aligned: Boolean,
    val frames: List<Frame>,
) {
    /** @property score -1 to 1, damped when that frame has no trend. */
    data class Frame(val frame: Timeframe, val score: Double, val up: List<String>, val down: List<String>, val adx: Double?)

    val verdict: String
        get() = when {
            aligned && percent >= 60 -> "All pointing up"
            aligned && percent <= -60 -> "All pointing down"
            percent >= 35 -> "Mostly up"
            percent <= -35 -> "Mostly down"
            else -> "Mixed"
        }

    companion object {
        private val WEIGHTS = linkedMapOf(Timeframe.M5 to 1.0, Timeframe.M15 to 1.5, Timeframe.H1 to 2.0, Timeframe.DAY to 2.5)

        fun of(fiveMinute: List<Candle>, daily: List<Candle>): Confluence? {
            val frames = WEIGHTS.keys.mapNotNull { f -> frame(f, if (f == Timeframe.DAY) daily else ChartBars.resample(fiveMinute, f)) }
            if (frames.isEmpty()) return null
            val percent = frames.sumOf { it.score * WEIGHTS.getValue(it.frame) } / frames.sumOf { WEIGHTS.getValue(it.frame) } * 100
            return Confluence(percent, frames.size > 1 && (frames.all { it.score > 0.15 } || frames.all { it.score < -0.15 }), frames)
        }

        private fun frame(f: Timeframe, bars: List<Candle>): Frame? {
            if (bars.size < 35) return null
            val c = StudyContext(bars, intraday = f != Timeframe.DAY)
            val i = bars.lastIndex
            val close = c.close[i]
            val e20 = Series.ema(c.close, 20)[i]
            val e50 = Series.ema(c.close, 50)[i]
            val rsi = ChartStudies.rsi(c.close, 14)[i]
            val line = Series.map2(Series.ema(c.close, 12), Series.ema(c.close, 26)) { a, b -> a - b }
            val signal = Series.ema(line, 9)[i]
            val adx = ChartStudies.dmi(c, 14, 14).third[i].takeUnless(Double::isNaN)
            val votes = listOf(
                "price over 20 EMA" to vote(close, e20),
                "20 EMA over 50" to vote(e20, e50),
                "Supertrend" to ChartStudies.superTrend(c, 10, 3.0).second[i],
                "RSI" to (if (rsi.isNaN()) null else if (rsi >= 55) 1 else if (rsi <= 45) -1 else 0),
                "MACD" to vote(line[i], signal),
            ).mapNotNull { (name, v) -> v?.let { name to it } }
            // A frame that is going nowhere should not outvote one that is trending.
            val conviction = if (adx == null) 1.0 else if (adx < 20) 0.6 else if (adx < 25) 1.0 else 1.2
            return Frame(f, (votes.sumOf { it.second }.toDouble() / votes.size * conviction).coerceIn(-1.0, 1.0), votes.filter { it.second > 0 }.map { it.first }, votes.filter { it.second < 0 }.map { it.first }, adx)
        }

        private fun vote(a: Double, b: Double): Int? = if (a.isNaN() || b.isNaN()) null else if (a >= b) 1 else -1
    }
}
