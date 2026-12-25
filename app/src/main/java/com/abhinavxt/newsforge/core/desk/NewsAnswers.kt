package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.filings.InsiderFiling
import com.abhinavxt.newsforge.core.filings.InsiderTrade
import com.abhinavxt.newsforge.core.filings.PledgeReading
import com.abhinavxt.newsforge.core.market.DeliveryDay
import com.abhinavxt.newsforge.core.market.DeliveryHistory
import com.abhinavxt.newsforge.core.market.DeliverySpike
import com.abhinavxt.newsforge.core.quote.PriceAlerts.rupees
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.ta.LiquidityTrap
import com.abhinavxt.newsforge.core.ta.OrderBlock
import com.abhinavxt.newsforge.core.ta.ZoneAnalysis
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

/** What the news and filings commands say. */
object NewsAnswers {

    data class Headline(val title: String, val outlet: String?, val atMillis: Long?, val symbols: List<String> = emptyList())

    private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val TIME = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.ENGLISH)

    fun news(symbol: String, stories: List<Headline>, now: Long): DeskAnswer {
        if (stories.isEmpty()) {
            return DeskAnswer("No news on $symbol on the phone, and Google News returned nothing.", listOf(symbol))
        }
        val lines = stories.sortedByDescending { it.atMillis ?: 0L }.take(8).map { s ->
            val by = listOfNotNull(s.outlet?.ifBlank { null }, s.atMillis?.let { age(it, now) }).joinToString(", ")
            if (by.isEmpty()) s.title else "${s.title} ($by)"
        }
        return DeskAnswer((listOf("News on $symbol, newest first:") + lines).joinToString("\n"), listOf(symbol))
    }

    /** [stories] are newest first, as the search returns them. */
    fun search(query: String, stories: List<Headline>): DeskAnswer {
        if (stories.isEmpty()) return DeskAnswer("Nothing matches \"$query\".")
        val shown = stories.take(10)
        val lines = shown.map { s ->
            val on = if (s.symbols.isEmpty()) "" else " (${s.symbols.joinToString(", ")})"
            listOfNotNull(s.atMillis?.let { date(it) }, s.title + on).joinToString(" · ")
        }
        val head = "${stories.size} ${if (stories.size == 1) "match" else "matches"} for \"$query\":"
        return DeskAnswer((listOf(head) + lines + more(stories.size - shown.size)).joinToString("\n"), shown.flatMap { it.symbols }.distinct())
    }

    fun insider(symbol: String, trades: List<InsiderTrade>, unread: Int, pledge: PledgeReading?, unanswered: Boolean): DeskAnswer {
        val lines = ArrayList<String>()
        when {
            unanswered -> lines += "NSE did not answer for $symbol, so its insider trades are not known."
            trades.isEmpty() && unread > 0 ->
                lines += "NSE lists $unread insider ${plural(unread, "filing")} on $symbol in 90 days, but the detail could not be read."
            trades.isEmpty() -> lines += "No insider trades filed on $symbol in the last 90 days."
            else -> {
                val net = net(trades)?.let { (bought, sold) ->
                    ": bought ${crore(bought)}, sold ${crore(sold)}, net ${signed(bought - sold)}"
                }.orEmpty()
                lines += "$symbol insiders, newest filings in 90 days$net."
                val notices = Notables.insiders(trades, setOf(symbol), Long.MIN_VALUE)
                lines += notices.take(6).map { "${it.title}: ${it.body}" }
                lines += more(notices.size - 6)
                if (unread > 0) lines += "$unread ${plural(unread, "filing")} could not be read."
            }
        }
        lines += when {
            pledge == null -> "No pledge figure came back from NSE."
            else -> listOfNotNull(
                pledge.promoterHoldingPercent?.let { "Promoters hold ${percent(it)}" },
                pledge.pledgedPercent?.let { "${percent(it)} of the promoters' stake is pledged" },
            ).joinToString("; ").ifEmpty { "NSE gave no pledge figure" } + pledge.asOf?.let { " (as of $it)" }.orEmpty() + "."
        }
        return DeskAnswer(lines.joinToString("\n"), listOf(symbol))
    }

    /** [checked] are the stocks NSE was asked about; [left] more were over the limit. */
    fun insiderMine(
        checked: List<String>,
        left: Int,
        trades: List<InsiderTrade>,
        unread: List<InsiderFiling>,
        pledges: Map<String, PledgeReading>,
        unanswered: Set<String>,
    ): DeskAnswer {
        val bySymbol = trades.groupBy { it.symbol }
        val found = checked.mapNotNull { symbol ->
            val own = bySymbol[symbol].orEmpty()
            val pledged = pledges[symbol]?.pledgedPercent?.takeIf { it > 0 }
            if (own.isEmpty() && pledged == null) return@mapNotNull null
            val net = net(own)
            val parts = listOfNotNull(
                own.count { it.buy == true }.takeIf { it > 0 }?.let { "$it ${plural(it, "buy")}" },
                own.count { it.buy == false }.takeIf { it > 0 }?.let { "$it ${plural(it, "sell")}" },
                own.count { it.buy == null }.takeIf { it > 0 }?.let { "$it other" },
                net?.let { "net ${signed(it.first - it.second)}" },
                pledged?.let { "${percent(it)} pledged" },
            )
            Triple(symbol, abs(net?.let { it.first - it.second } ?: 0.0), "$symbol: ${parts.joinToString(", ")}")
        }.sortedByDescending { it.second }

        val answered = checked.size - unanswered.size
        val lines = ArrayList<String>()
        lines += when {
            found.isNotEmpty() -> "Insider trades and pledges on your stocks, newest filings in 90 days:"
            answered == 0 -> "NSE did not answer, so no insider trades are known."
            else -> "No insider trades or pledges came back for $answered of your stocks in 90 days."
        }
        lines += found.take(8).map { it.third }
        lines += more(found.size - 8)
        val unreadable = unread.map { it.symbol }.distinct().filter { it !in bySymbol }
        if (unreadable.isNotEmpty()) lines += "Filing detail could not be read for ${names(unreadable)}."
        if (unanswered.isNotEmpty() && answered > 0) lines += "NSE did not answer for ${names(unanswered.sorted())}."
        if (left > 0) lines += "$left more not checked: ${checked.size} stocks at a time. `insider SYM` checks one."
        return DeskAnswer(lines.joinToString("\n"), checked)
    }

    /** [days] is how many delivery files list the stock; [spike] is null when they are too few. */
    fun delivery(symbol: String, spike: DeliverySpike?, days: Int): DeskAnswer {
        val text = when {
            days == 0 -> "$symbol is not in NSE's delivery files of the last month."
            spike == null -> "Only $days ${plural(days, "day")} of delivery for $symbol; at least 6 are needed."
            else -> {
                val day = spike.latest
                "$symbol: ${percent(day.percent)} delivered on ${DAY.format(day.day)} against ${percent(spike.usualPercent)} usual; " +
                    "${times(spike.times)} the usual shares: ${spike.read}.\n" +
                    "Closed ${rupees(day.close)} that day, ${change(day)}."
            }
        }
        return DeskAnswer(text, listOf(symbol))
    }

    fun deliveryMine(on: LocalDate, mine: Int, spikes: List<DeliverySpike>): DeskAnswer {
        if (spikes.isEmpty()) {
            return DeskAnswer(
                "None of your $mine stocks had ${times(DeliveryHistory.SPIKE)} its usual delivery on ${DAY.format(on)}.",
            )
        }
        val shown = spikes.sortedByDescending { it.times }.take(10)
        val lines = shown.map {
            "${it.symbol} ${times(it.times)}: ${percent(it.latest.percent)} delivered, ${change(it.latest)}, ${it.read}"
        }
        return DeskAnswer(
            (listOf("Delivery of your stocks on ${DAY.format(on)}, against usual:") + lines + more(spikes.size - shown.size))
                .joinToString("\n"),
            shown.map { it.symbol },
        )
    }

    fun orderBlock(
        symbol: String,
        zones: ZoneAnalysis?,
        price: Double,
        source: String,
        priceAtMillis: Long?,
        board: BoardRow?,
        boardAtMillis: Long?,
    ): DeskAnswer {
        val ranked = board?.let { row ->
            "On the Board: ${row.side.label.lowercase(Locale.ROOT)} rank ${row.rank}, score ${row.score}" +
                boardAtMillis?.let { " (board of ${TIME.format(zoned(it))})" }.orEmpty() + "."
        }
        val block = zones?.active
        if (block == null) {
            return DeskAnswer(listOfNotNull("No live order block for $symbol.", ranked).joinToString("\n"), listOf(symbol))
        }
        val where = when {
            price > block.top -> "${percent2(abs(zones.distancePercent ?: 0.0))} above it"
            price < block.bottom -> "${percent2(abs(zones.distancePercent ?: 0.0))} below it"
            else -> "inside it"
        }
        val at = priceAtMillis?.let { ", ${TIME.format(zoned(it))}" }.orEmpty()
        val other = if (block.bullish) zones.bearishBlock else zones.bullishBlock
        val lines = listOfNotNull(
            "$symbol: ${side(block)} order block ${range(block)} in play; price ${rupees(price)} is $where.",
            "Price: $source$at.",
            other?.let { "Other side: ${side(it)} block ${range(it)}." }
                ?: "No live ${if (block.bullish) "bearish" else "bullish"} block.",
            zones.resting.takeIf { it.isNotEmpty() }
                ?.let { levels -> "Liquidity resting: ${levels.joinToString(", ") { "${it.kind} ${rupees(it.price)}" }}." },
            zones.recentTrap?.let { trap(it) },
            "The price is at the block with a sweep the same way.".takeIf { zones.reversal },
            ranked,
        )
        return DeskAnswer(lines.joinToString("\n"), listOf(symbol))
    }

    private fun side(block: OrderBlock) = if (block.bullish) "bullish" else "bearish"

    private fun range(block: OrderBlock) = "${rupees(block.bottom)} to ${rupees(block.top)}"

    private fun trap(t: LiquidityTrap): String {
        val caught = if (t.bullish) "sellers caught below" else "buyers caught above"
        return "Recent trap: $caught ${rupees(t.price)} on ${date(t.openTimeMillis)}."
    }

    /** Bought and sold, in rupees; null when no trade carries both a side and a value. */
    private fun net(trades: List<InsiderTrade>): Pair<Double, Double>? {
        val valued = trades.filter { it.buy != null && it.valueRupees != null }
        if (valued.isEmpty()) return null
        return valued.filter { it.buy == true }.sumOf { it.valueRupees!! } to valued.filter { it.buy == false }.sumOf { it.valueRupees!! }
    }

    private fun crore(rupees: Double) = String.format(Locale.US, "₹%,.2f Cr", rupees / 1e7)

    private fun signed(rupees: Double) = (if (rupees < 0) "-" else "+") + crore(abs(rupees))

    private fun percent(v: Double) = String.format(Locale.US, "%.1f%%", v)

    private fun percent2(v: Double) = String.format(Locale.US, "%.2f%%", v)

    private fun times(v: Double) = String.format(Locale.US, "%.1f×", v)

    private fun change(day: DeliveryDay) = String.format(Locale.US, "price %+.1f%%", day.changePercent)

    private fun plural(n: Int, word: String) = if (n == 1) word else word + "s"

    private fun more(left: Int): List<String> = if (left > 0) listOf("and $left more") else emptyList()

    private fun names(all: List<String>): String =
        all.take(3).joinToString(", ") + if (all.size > 3) " and ${all.size - 3} more" else ""

    private fun zoned(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE)

    private fun date(millis: Long): String = DAY.format(zoned(millis))

    private fun age(millis: Long, now: Long): String {
        val minutes = (now - millis).coerceAtLeast(0) / 60_000
        return when {
            minutes < 60 -> "${minutes}m ago"
            minutes < 24 * 60 -> "${minutes / 60}h ago"
            else -> date(millis)
        }
    }
}
