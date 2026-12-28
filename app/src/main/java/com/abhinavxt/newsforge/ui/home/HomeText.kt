package com.abhinavxt.newsforge.ui.home

import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.home.HeldTotals
import com.abhinavxt.newsforge.core.home.HomeLayout
import com.abhinavxt.newsforge.core.home.HomeUniverse
import com.abhinavxt.newsforge.core.ipo.IpoListing
import com.abhinavxt.newsforge.core.ipo.IpoStatus
import com.abhinavxt.newsforge.core.lists.NamedList
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.data.HomeAccount
import com.abhinavxt.newsforge.data.ZERODHA_UNREAD
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs

/** The home page's words and groupings, kept apart from the composables so they can be tested. */

/** ₹14,910 · ₹2.09 L · ₹1.40 Cr, with a minus sign for a loss, and a plus when [signed]. */
internal fun money(value: Double, signed: Boolean = false): String {
    val size = amount(value)
    val body = when {
        size.second.isEmpty() -> "₹" + size.first
        else -> "₹${size.first} ${if (size.second == "crore") "Cr" else "L"}"
    }
    val nothing = body == "₹0"
    return when {
        value < 0 && !nothing -> "−$body"
        signed && !nothing -> "+$body"
        else -> body
    }
}

/** [money] as TalkBack should say it. */
internal fun spokenMoney(value: Double): String {
    val (number, unit) = amount(value)
    val sign = if (value < 0 && number != "0") "minus " else ""
    return sign + listOf(number, unit, "rupees").filter { it.isNotEmpty() }.joinToString(" ")
}

private fun amount(value: Double): Pair<String, String> {
    val size = abs(value)
    return when {
        size >= 1e7 -> String.format(Locale.US, "%.2f", size / 1e7) to "crore"
        size >= 1e5 -> String.format(Locale.US, "%.2f", size / 1e5) to "lakh"
        else -> String.format(Locale.US, "%,.0f", size) to ""
    }
}

internal fun price(value: Double): String = String.format(Locale.US, "%,.2f", value)

/** "up 1.20 percent", "down 0.01 percent" or "unchanged". */
internal fun spokenMove(percent: Double): String {
    val size = String.format(Locale.US, "%.2f", abs(percent))
    return when {
        size == "0.00" -> "unchanged"
        percent > 0 -> "up $size percent"
        else -> "down $size percent"
    }
}

/** The points an index has moved, from where it is and its move in per cent. */
internal fun points(last: Double, percent: Double): Double = last - last / (1 + percent / 100)

private fun shareCount(shares: Double): String =
    if (shares == Math.floor(shares)) String.format(Locale.US, "%,.0f", shares) else String.format(Locale.US, "%,.3f", shares)

/** What is left out of the account card's figures, or priced at an old price; one line each. */
internal fun captions(held: HeldTotals): List<String> = buildList {
    if (held.uncostedCount > 0) {
        val others = held.uncostedCount - 1
        val who = held.uncostedSymbols.first() + when (others) {
            0 -> ""
            1 -> " and 1 other"
            else -> " and $others others"
        }
        val one = held.uncostedShares == 1.0
        add("${shareCount(held.uncostedShares)} ${if (one) "share" else "shares"} of $who ${if (one) "has" else "have"} no buy price, not in P&L")
    }
    if (held.unpriced > 0) add("${held.unpriced} ${if (held.unpriced == 1) "holding" else "holdings"} without a price, not in Current")
    if (held.stalePrices > 0) add("${held.stalePrices} ${if (held.stalePrices == 1) "holding" else "holdings"} at an old price")
}

/** NSE's "NIFTY 500" as the page writes it. */
internal fun indexLabel(name: String): String =
    name.split(' ').joinToString(" ") { if (it == "IT" || it == "VIX" || it == "FMCG") it else it.lowercase(Locale.US).replaceFirstChar(Char::uppercase) }

internal fun universeLabel(universe: HomeUniverse, named: List<NamedList>): String = when (universe) {
    is HomeUniverse.Index -> indexLabel(universe.name)
    HomeUniverse.Followed -> "Followed stocks"
    is HomeUniverse.Named -> named.firstOrNull { it.id == universe.id }?.name ?: universeLabel(HomeUniverse.DEFAULT, named)
    is HomeUniverse.Unknown -> universeLabel(HomeUniverse.DEFAULT, named)
}

/** Whether the floating button can open [symbol]: the chart draws stocks, not indices. */
internal fun chartable(symbol: String, indices: Collection<String>): Boolean =
    symbol.isNotBlank() && ' ' !in symbol && symbol !in indices

internal fun HomeLayout.chartShown(indices: Collection<String>): Boolean = chartButton && chartable(chartSymbol, indices)

/** [typed] as a ticker the chart button can open: a stock that [search] knows by that very symbol; else null. */
internal suspend fun listedSymbol(typed: String, indices: Collection<String>, search: suspend (String) -> List<String>): String? {
    val symbol = typed.trim().uppercase(Locale.US)
    return symbol.takeIf { chartable(it, indices) && it in search(it) }
}

/**
 * What the account card says beside or in place of its figures; null when the figures say it all.
 * "No holdings" is said only after Zerodha has been read.
 */
internal fun accountNote(account: HomeAccount): String? {
    val error = account.error
    return when {
        !account.signedIn -> error
        error != null -> if (error == ZERODHA_UNREAD) error else "$ZERODHA_UNREAD. $error"
        account.atMillis == null -> "Reading your Zerodha account…"
        account.summary.holdings == null -> "No holdings in your Zerodha account."
        else -> null
    }
}

/** What a list says while it has no stocks or no prices because they could not be fetched. */
internal const val PULL_AGAIN = "Could not update. Pull to try again."

internal fun deletedListNotice(): String =
    "The list chosen for Home was deleted. Showing ${universeLabel(HomeUniverse.DEFAULT, emptyList())}."

/** A header index changed at [at]; choosing the other one's name swaps the two. */
internal fun chooseIndex(indices: List<String>, at: Int, name: String): List<String> {
    val out = indices.toMutableList()
    val other = out.indexOf(name)
    if (at >= out.size) {
        if (other < 0) out += name
        return out
    }
    if (other >= 0 && other != at) out[other] = out[at]
    out[at] = name
    return out
}

internal data class Groups<T>(val today: List<T>, val upcoming: List<T>)

/** Today is what can be bid for, or lists, on [today]; upcoming has not opened. */
internal fun ipoGroups(listings: List<IpoListing>, today: LocalDate): Groups<IpoListing> {
    val now = listings.filter { it.status == IpoStatus.OPEN || it.status == IpoStatus.CLOSING_TODAY || it.listing == today }
    val later = listings.filter { it.status == IpoStatus.UPCOMING && it !in now }
    return Groups(now.sortedBy { it.close ?: LocalDate.MAX }, later.sortedBy { it.open ?: LocalDate.MAX })
}

internal fun eventDay(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

internal fun eventGroups(events: List<UpcomingEvent>, today: LocalDate): Groups<UpcomingEvent> {
    val sorted = events.sortedWith(compareBy({ eventDay(it.dateMillis) }, { it.symbol }))
    return Groups(sorted.filter { eventDay(it.dateMillis) == today }, sorted.filter { eventDay(it.dateMillis) > today })
}
