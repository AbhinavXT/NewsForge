package com.abhinavxt.newsforge.core.plan

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.strategy.MarketType
import java.time.Instant
import java.util.Locale
import kotlin.math.abs
import kotlin.math.sqrt

/** Reasons to think twice before a trade. They warn, never block, and are kept on the trade. Names are stored; do not rename. */
enum class PreTrade(val label: String) {
    RESULTS_SOON("Results due"),
    LOW_REWARD("Small reward"),
    AGAINST_MARKET("Against the market"),
    WILD_MARKET("Wild market"),
    SAME_BET("Same bet twice"),
    INSIDERS_SELLING("Insiders selling"),
    DAY_LIMIT("Past the day's loss limit"),
    ;

    companion object {
        const val RESULTS_DAYS = 5
        const val MIN_REWARD = 1.5
        const val SAME_MOVE = 0.7
        private const val SESSIONS = 60

        fun encode(flags: Set<PreTrade>): String = flags.sorted().joinToString(",") { it.name }
        fun decode(raw: String?): Set<PreTrade> = raw.orEmpty().split(',').mapNotNull { n -> entries.firstOrNull { it.name == n } }.toSet()

        /** What is known about the stock and the market; anything null is simply not checked. */
        data class Facts(
            val daysToResults: Int? = null,
            val market: MarketType? = null,
            /** Net rupees insiders bought in 90 days; negative is selling. */
            val insiderNet: Double? = null,
            val bars: List<Candle> = emptyList(),
            /** Daily bars of the other open trades, with their direction. */
            val open: Map<String, Pair<Boolean, List<Candle>>> = emptyMap(),
            val overLimit: Boolean = false,
        )

        fun check(plan: TradePlan, target: Double?, facts: Facts): Map<PreTrade, String> = buildMap {
            facts.daysToResults?.takeIf { it in 0..RESULTS_DAYS }?.let {
                put(RESULTS_SOON, "Results ${if (it == 0) "today" else "in $it day${if (it == 1) "" else "s"}"}: the price can jump past your stop.")
            }
            target?.let { t ->
                val reward = (if (plan.long) t - plan.entry else plan.entry - t) / plan.riskPerShare
                if (reward < MIN_REWARD) put(LOW_REWARD, "The target pays %.1f times the risk; aim for %.1f or more.".format(Locale.US, reward, MIN_REWARD))
            }
            when (facts.market) {
                MarketType.WILD -> put(WILD_MARKET, "The Nifty is swinging far more than usual, so stops get hit by noise. Trade smaller.")
                MarketType.DOWN -> if (plan.long) put(AGAINST_MARKET, "The Nifty is trending down and this is a buy.")
                MarketType.UP -> if (!plan.long) put(AGAINST_MARKET, "The Nifty is trending up and this is a short.")
                else -> Unit
            }
            facts.open.mapNotNull { (symbol, other) ->
                val c = correlation(facts.bars, other.second) ?: return@mapNotNull null
                // The same way round and moving together, or opposite ways round on stocks that move apart.
                symbol.takeIf { if (other.first == plan.long) c >= SAME_MOVE else c <= -SAME_MOVE }
            }.takeIf { it.isNotEmpty() }?.let { put(SAME_BET, "Moves with ${it.joinToString()}, which you already hold: one piece of news hits both.") }
            facts.insiderNet?.takeIf { it < 0 && plan.long }?.let {
                put(INSIDERS_SELLING, "Insiders sold ₹%,.1f crore more than they bought in 90 days.".format(Locale.US, -it / 1e7))
            }
            if (facts.overLimit) put(DAY_LIMIT, "You have reached the loss you set for one day. Stop here.")
        }

        fun correlation(a: List<Candle>, b: List<Candle>): Double? {
            val other = moves(b)
            val pairs = moves(a).mapNotNull { (day, x) -> other[day]?.let { x to it } }.takeLast(SESSIONS)
            if (pairs.size < 30) return null
            val ma = pairs.sumOf { it.first } / pairs.size
            val mb = pairs.sumOf { it.second } / pairs.size
            val spread = sqrt(pairs.sumOf { (it.first - ma) * (it.first - ma) } * pairs.sumOf { (it.second - mb) * (it.second - mb) })
            return if (spread == 0.0) null else pairs.sumOf { (it.first - ma) * (it.second - mb) } / spread
        }

        private fun moves(bars: List<Candle>) = bars.zipWithNext().associate { (p, c) ->
            Instant.ofEpochMilli(c.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate() to c.close / p.close - 1
        }

        /** What trades taken past each warning went on to do, the costliest first, against the clean ones. */
        fun cost(closed: List<JournalEntry>): List<SliceStats> {
            if (closed.none { it.flags.isNotEmpty() }) return emptyList()
            return entries.mapNotNull { f -> JournalAnalytics.slice(f.label, closed.filter { f in it.flags }) }.sortedBy { it.rupees } +
                listOfNotNull(JournalAnalytics.slice("No warning", closed.filter { it.flags.isEmpty() }))
        }
    }
}

object LossLimit {

    /** Rupees lost (negative) or made on trades closed today. */
    fun today(entries: List<JournalEntry>, nowMillis: Long): Double {
        val today = day(nowMillis)
        return entries.filter { e -> e.closedAtMillis?.let(::day) == today }.sumOf { it.profitRupees ?: 0.0 }
    }

    fun reached(entries: List<JournalEntry>, limitRupees: Double, nowMillis: Long): Boolean =
        limitRupees > 0 && today(entries, nowMillis) <= -abs(limitRupees)

    private fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()
}
