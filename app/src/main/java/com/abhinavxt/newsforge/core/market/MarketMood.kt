package com.abhinavxt.newsforge.core.market

import com.abhinavxt.newsforge.core.quote.MarketBreadth
import com.abhinavxt.newsforge.core.quote.OvernightCue
import com.abhinavxt.newsforge.core.scan.MarketMovers
import java.util.Locale

/** How friendly the tape is to a long trade today. */
enum class MoodLevel(val label: String, val advice: String) {
    FAVOURABLE("Favourable", "Breadth and volatility support longs. Normal size."),
    MIXED("Mixed", "No clear tailwind. Be picky and size down."),
    AVOID_LONGS("Avoid longs", "The market is against buyers. Sit out or trade very small."),
}

data class MoodReading(
    val level: MoodLevel,
    val score: Int,
    /** Each input, said in words, with whether it helped (+1), hurt (-1) or neither. */
    val reasons: List<Pair<String, Int>>,
)

/**
 * A regime check, not a stock pick: whether today is a day to press or to step aside.
 *
 * Four things a short-term buyer already glances at, each worth a point either way —
 * how many stocks are rising against falling, which way the index is going, India VIX
 * (the market's own fear gauge) and what foreign funds did yesterday. Two points or more
 * either way decides; anything in between is mixed, which is the honest answer most days.
 */
object MarketMoods {

    data class Inputs(
        val advances: Int?,
        val declines: Int?,
        val niftyChangePercent: Double?,
        val vix: Double?,
        val vixChangePercent: Double?,
        /** Net FII/FPI cash-market flow, ₹ crore, last reported day. */
        val fiiNetCrore: Double?,
        /**
         * Gift Nifty's move, read in place of the index before the open, when the index's
         * own change is still yesterday's.
         */
        val giftNiftyChangePercent: Double? = null,
    )

    /** [preOpen] drops the index and breadth, which until the open are still the last session's. */
    fun inputs(
        breadth: MarketBreadth?,
        stats: MarketStats?,
        movers: MarketMovers?,
        cue: OvernightCue?,
        vix: Double?,
        vixChange: Double?,
        flows: List<InstitutionalFlow>?,
        preOpen: Boolean,
    ) = Inputs(
        // The index universe first; the whole exchange when no quote fetch has run.
        advances = (breadth?.advances ?: stats?.advances)?.takeUnless { preOpen },
        declines = (breadth?.declines ?: stats?.declines)?.takeUnless { preOpen },
        niftyChangePercent = (movers?.indexChangePercent ?: breadth?.medianChangePercent)?.takeUnless { preOpen },
        giftNiftyChangePercent = cue?.giftNiftyChangePercent,
        vix = vix,
        vixChangePercent = vixChange,
        fiiNetCrore = flows?.let(InstitutionalFlows::fiiNet),
    )

    fun read(inputs: Inputs): MoodReading? {
        val reasons = ArrayList<Pair<String, Int>>()
        val adv = inputs.advances
        val dec = inputs.declines
        if (adv != null && dec != null && adv + dec > 0) {
            val ratio = adv.toDouble() / maxOf(dec, 1)
            val point = when {
                ratio >= 1.5 -> 1
                ratio <= 0.67 -> -1
                else -> 0
            }
            reasons += "Breadth $adv up, $dec down" to point
        }
        inputs.niftyChangePercent?.let { change ->
            val point = when {
                change >= 0.3 -> 1
                change <= -0.3 -> -1
                else -> 0
            }
            reasons += "Index ${"%+.2f".format(Locale.US, change)}%" to point
        } ?: inputs.giftNiftyChangePercent?.let { change ->
            val point = when {
                change >= 0.3 -> 1
                change <= -0.3 -> -1
                else -> 0
            }
            reasons += "Gift Nifty ${"%+.2f".format(Locale.US, change)}%" to point
        }
        inputs.vix?.let { vix ->
            val rising = (inputs.vixChangePercent ?: 0.0) >= 5.0
            val point = when {
                vix >= 18.0 || rising -> -1
                vix <= 13.0 -> 1
                else -> 0
            }
            val change = inputs.vixChangePercent?.let { " (${"%+.1f".format(Locale.US, it)}%)" }.orEmpty()
            reasons += "India VIX ${"%.2f".format(Locale.US, vix)}$change" to point
        }
        inputs.fiiNetCrore?.let { net ->
            val point = when {
                net >= 1000 -> 1
                net <= -2000 -> -1
                else -> 0
            }
            reasons += "FII net ₹${"%,.0f".format(Locale.US, net)} cr" to point
        }
        if (reasons.isEmpty()) return null
        val score = reasons.sumOf { it.second }
        val level = when {
            score >= 2 -> MoodLevel.FAVOURABLE
            score <= -2 -> MoodLevel.AVOID_LONGS
            else -> MoodLevel.MIXED
        }
        return MoodReading(level, score, reasons)
    }
}

/** One day's institutional cash-market flows, from NSE's FII/DII report. */
data class InstitutionalFlow(val category: String, val netCrore: Double, val date: String)

object InstitutionalFlows {
    fun parse(rows: List<Map<String, String?>>): List<InstitutionalFlow> = rows.mapNotNull { row ->
        val category = row["category"]?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val net = row["netValue"]?.replace(",", "")?.trim()?.toDoubleOrNull() ?: return@mapNotNull null
        InstitutionalFlow(category, net, row["date"].orEmpty())
    }

    fun fiiNet(flows: List<InstitutionalFlow>): Double? =
        flows.firstOrNull { it.category.contains("FII", ignoreCase = true) }?.netCrore
}

/** India VIX from the all-indices response. */
object Vix {
    fun from(rows: List<Map<String, String?>>): Pair<Double, Double?>? {
        val row = rows.firstOrNull { it["index"]?.contains("VIX", ignoreCase = true) == true }
            ?: rows.firstOrNull { it["indexSymbol"]?.contains("VIX", ignoreCase = true) == true }
            ?: return null
        val last = row["last"]?.replace(",", "")?.toDoubleOrNull() ?: return null
        return last to row["percentChange"]?.toDoubleOrNull()
    }
}
