package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.desk.lastClose
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.atClose
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Something the range needs is not to hand, so none is shown rather than one worked out from less. */
enum class NoRange(val words: String) {
    DATES("Split and bonus dates are not known, so no range."),
    PRICE("No current price for the stock, so no range."),
}

/**
 * The broker calls on one stock as the News tab's card, the Overview strip and the Desk `targets` command all
 * show them. All three come through [of], so their figures cannot differ for the same inputs.
 *
 * @property price the price the range was held against.
 * @property noRange why there are targets but no range.
 * @property incomplete a web search has not answered: the figures are from the headlines at hand.
 */
data class BrokerShown(val view: BrokerView, val price: Double?, val noRange: NoRange?, val incomplete: Boolean = false) {

    /** How many calls the card lists, the replaced and old ones too. */
    val listed: Int get() = view.calls.size + view.earlier.size + view.older.size

    fun countLine(): String = if (view.calls.isEmpty()) "none in the last 4 months" else "${view.calls.size} in the last 4 months"

    /** "Targets ₹980 to ₹1,300, middle ₹1,150 (+6% from now)"; null without a range. */
    fun rangeLine(): String? = view.consensus?.let { c ->
        val gap = price?.takeIf { it > 0 }?.let { " (${String.format(Locale.US, "%+.0f%%", (c.median / it - 1) * 100)} from now)" }.orEmpty()
        "Targets ${money(c.low)} to ${money(c.high)}, ${middle(c.median)}$gap"
    }

    /** "from 3 targets", what the range counts; null without a range. */
    fun countedWords(): String? = view.consensus?.let { "from ${it.count} targets" }

    /** "4 buy · 1 hold · 1 sell"; null when no call says which. */
    fun ratingLine(): String? = Rating.entries
        .mapNotNull { rating -> view.count(rating).takeIf { it > 0 }?.let { "$it ${rating.name.lowercase(Locale.US)}" } }
        .joinToString(" · ")
        .ifEmpty { null }

    /** What stands in place of a range; null when there is one, or no target to make it from. */
    fun noRangeLine(): String? = when {
        view.consensus != null || view.calls.none { it.target != null } -> null
        noRange != null -> noRange.words
        view.notes.isNotEmpty() -> "One target found; two are needed for a range."
        else -> null
    }

    /** Stands with the figures wherever they are shown. */
    fun incompleteLine(): String? = "Some web headlines are missing, so this may be incomplete.".takeIf { incomplete }

    /** What decides the card's rows and the lines in them. A new price or percentage changes none of it. */
    fun outline(): List<Any?> = listOf(view.consensus != null, countLine(), ratingLine(), noRangeLine(), incompleteLine()) +
        (view.calls + view.earlier + view.older).map { c -> listOf(c.broker, c.target, c.leftOut != null, c.versions.map { it.id }) }

    /** "Citi · Buy · ₹1,300 · 19 Dec". */
    fun callLine(call: BrokerCall, nowMillis: Long): String {
        val target = call.target?.let { price ->
            val earlier = call.targetAt?.takeIf { it != call.at }
            money(price) + earlier?.let { " (given ${date(it, nowMillis)})" }.orEmpty()
        }
        return listOfNotNull(
            call.broker ?: "Broker not named",
            call.rating?.name?.lowercase(Locale.US)?.replaceFirstChar { it.uppercase(Locale.US) },
            target,
            call.at?.let { date(it, nowMillis) } ?: "no date",
        ).joinToString(" · ")
    }

    companion object {
        /**
         * @param stored the stock's stored versions.
         * @param web the web list of the stock's page; null while not answered.
         * @param found stories searched for by their targets, every one of them; null while not answered.
         * @param exDates ex-dates of the stock's splits and bonuses; null while not known.
         * @param stale a search was refused, and the copy standing in for it is old.
         */
        fun of(
            symbol: String,
            stored: List<NewsVersion>,
            web: List<NewsVersion>?,
            found: List<NewsVersion>?,
            lexicon: SymbolLexicon,
            lastPrice: Double?,
            exDates: List<LocalDate>?,
            nowMillis: Long,
            stale: Boolean = false,
        ): BrokerShown {
            val missing = when {
                exDates == null -> NoRange.DATES
                lastPrice == null -> NoRange.PRICE
                else -> null
            }
            val view = BrokerCalls.of(
                stored + web.orEmpty() + found.orEmpty(), symbol.trim().uppercase(), nowMillis,
                lexicon = lexicon, lastPrice = lastPrice.takeIf { missing == null }, exDates = exDates.orEmpty(),
            )
            return BrokerShown(view, lastPrice, missing, incomplete = web == null || found == null || stale)
        }

        /** "middle ₹1,150", as every screen words it. */
        fun middle(value: Double): String = "middle ${money(value)}"

        /** Whole rupees without paise, so a target reads the same everywhere. */
        fun money(value: Double): String = "₹" + String.format(Locale.US, if (value % 1.0 == 0.0) "%,.0f" else "%,.2f", value)

        private fun date(millis: Long, nowMillis: Long): String {
            val day = day(millis)
            return (if (day.year == day(nowMillis).year) DAY else DAY_YEAR).format(day)
        }

        private fun day(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

        private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.US)
        private val DAY_YEAR = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)
    }
}

/** A last close older than this is no price to hold a target against, on the page or in Desk. */
private const val PRICE_LOOKBACK_MS = 14L * 24 * 60 * 60 * 1000

/**
 * The price the broker range is held against: a quote from the running or last session, at its close once that
 * is in, else the last close held. Null when there is neither.
 *
 * @param finalDaily the stock's final daily bars, oldest first.
 */
fun brokerPrice(quote: DeskPayload?, finalDaily: List<Candle>, nowMillis: Long): Double? {
    fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()
    val recent = finalDaily.filter { nowMillis - it.openTimeMillis <= PRICE_LOOKBACK_MS }
    val closed = atClose(quote, recent)
    val session = day(if (MarketClock.phase(nowMillis) == MarketPhase.OPEN) nowMillis else MarketClock.lastCloseMillis(nowMillis))
    val at = closed?.timestampMillis
    return closed?.ltp?.takeIf { at != null && day(at) >= session } ?: lastClose(recent, nowMillis)?.first
}
