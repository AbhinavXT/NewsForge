package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.tag.Tone
import com.abhinavxt.newsforge.core.tag.Tones
import kotlin.math.exp
import kotlin.math.ln

/** A headline that might explain a fall. */
data class FallStory(val title: String, val source: String?, val link: String, val atMillis: Long)

/**
 * How likely a stock is to bounce after a hard fall, or to run 5% inside one day.
 *
 * Both were measured on 151 NSE stocks over December 2024 to December 2026. Fitted on one
 * half of that and checked on the other, the third of falls it liked best bounced 47–57% of
 * the time and the third it liked least 17–21%. They are odds, not forecasts: even the
 * swingiest stocks run 5% on about one day in four.
 */
object DaySwings {

    /** A day's fall worth explaining, per cent. */
    const val FALL_PERCENT = 4.0
    /** A bounce: the next session's high at least this far above the fallen close. */
    const val BOUNCE_PERCENT = 3.0
    /** A run: the high at least this far above the low, with the close in the upper half. */
    const val RUN_PERCENT = 5.0
    private const val SESSIONS = 20

    /** The usual high-to-low range over the last [SESSIONS] sessions, per cent of price. */
    fun averageRange(before: List<Candle>): Double? =
        before.takeLast(SESSIONS).takeIf { it.size == SESSIONS }?.map { (it.high - it.low) / it.close * 100 }?.average()

    fun averageVolume(before: List<Candle>): Double? =
        before.takeLast(SESSIONS).takeIf { it.size == SESSIONS }?.map { it.volume }?.average()?.takeIf { it > 0 }

    /**
     * Chance the next session trades [BOUNCE_PERCENT] above this close. A fall the whole
     * market shared bounces about twice as often as one the stock had to itself.
     */
    fun bounceChance(indexChange: Double, averageRange: Double, volumeRatio: Double, closeInRange: Double): Double {
        val z = -3.7 + 0.72 * (-indexChange).coerceIn(-1.0, 3.0) + 0.53 * averageRange.coerceIn(1.0, 8.0) +
            0.13 * ln(volumeRatio.coerceIn(0.3, 8.0)) + 1.45 * closeInRange.coerceIn(0.0, 1.0)
        return 1 / (1 + exp(-z))
    }

    /** Chance the next session is a run of [RUN_PERCENT] or more, from how it usually moves and how it moved today. */
    fun runChance(averageRange: Double, todayRange: Double): Double {
        val usual = when {
            averageRange < 2 -> 0.005
            averageRange < 3 -> 0.023
            averageRange < 4 -> 0.06
            averageRange < 5 -> 0.125
            else -> 0.20
        }
        val today = todayRange / averageRange
        val chance = usual * when {
            today < 0.8 -> 0.8
            today < 1.3 -> 1.0
            today < 2 -> 1.3
            else -> 1.85
        }
        // Too few cases above this to promise more.
        return chance.coerceAtMost(0.30)
    }

    /** This stock's own falls of [FALL_PERCENT] or more: how many bounced the next session, of how many. */
    fun ownBounces(bars: List<Candle>): Pair<Int, Int> {
        val next = (1 until bars.lastIndex).filter { bars[it].close <= bars[it - 1].close * (1 - FALL_PERCENT / 100) }
            .map { bars[it + 1].high >= bars[it].close * (1 + BOUNCE_PERCENT / 100) }
        return next.count { it } to next.size
    }

    fun isRun(b: Candle): Boolean = b.high >= b.low * (1 + RUN_PERCENT / 100) && b.close - b.low >= (b.high - b.low) / 2

    private val WHY = Regex("\\b(why|after|as|on|amid|over|due to|following)\\b", RegexOption.IGNORE_CASE)
    private val DROP = Regex("\\b(fall|fell|drop|slump|plunge|tank|crash|tumble|slide|slip|sink|decline|crack|hit|lower)\\w*", RegexOption.IGNORE_CASE)
    private val JUMP = Regex("\\b(rise|rose|jump|surge|soar|rally|rallies|gain|climb|zoom|spike|skyrocket|higher)\\w*|\\bup\\b|\\bhits? (a |an |fresh |new )*(record|upper|high|\\d+-week high)", RegexOption.IGNORE_CASE)
    private const val WINDOW_MS = 2L * 24 * 60 * 60 * 1000

    /**
     * The stories most likely to explain a fall, best first: "falls 6% after RBI order" over
     * a bad-news story, over anything else recent. Good news is no explanation, so it is left out;
     * for a stock that rose ([rising]) it is the other way round.
     */
    fun explain(stories: List<FallStory>, nowMillis: Long, limit: Int = 2, rising: Boolean = false): List<FallStory> {
        // Back from the last close, not from now: after a long weekend the reason is four days old.
        val since = MarketClock.lastCloseMillis(nowMillis) - WINDOW_MS
        return stories
            .filter { it.atMillis in since..nowMillis }
            .distinctBy { it.title.lowercase().take(40) }
            .mapNotNull { story ->
                val moved = (if (rising) JUMP else DROP).containsMatchIn(story.title)
                val says = moved && WHY.containsMatchIn(story.title)
                val tone = Tones.of(story.title)
                val against = if (rising) Tone.NEGATIVE else Tone.POSITIVE
                val rank = when {
                    says && tone != against -> 3
                    tone == (if (rising) Tone.POSITIVE else Tone.NEGATIVE) -> 2
                    tone == Tone.NEUTRAL -> 1
                    else -> return@mapNotNull null
                }
                rank to story
            }
            .sortedWith(compareByDescending<Pair<Int, FallStory>> { it.first }.thenByDescending { it.second.atMillis })
            .map { it.second }.take(limit)
    }
}
