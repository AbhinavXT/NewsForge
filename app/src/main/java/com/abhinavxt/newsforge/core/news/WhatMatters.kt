package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.calendar.ResultHeadlines
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.EarningsHistory
import com.abhinavxt.newsforge.core.quote.SessionCloses
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.research.CompanySize
import com.abhinavxt.newsforge.core.research.FilingImpact
import com.abhinavxt.newsforge.core.ta.ChartBars
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import java.time.Instant
import kotlin.math.abs

/**
 * The stock's move on the first session that could react to an event.
 *
 * @param soFar that session is still trading.
 * @param nextDay it is a later day than the story's own, as for one after the close or on a holiday.
 */
data class DayMove(val percent: Double, val soFar: Boolean, val nextDay: Boolean = false) {
    val words: String
        get() = when {
            soFar -> "so far today"
            nextDay -> "next trading day"
            else -> "that day"
        }
}

/** The few events of the last month worth seeing first. */
object WhatMatters {

    const val MAX = 5

    /** Fewer than this is no list at all. */
    private const val MIN = 2

    /** A list this short can be read whole, and the picks would only repeat it. */
    private const val SHORT_LIST = 5

    private const val DAYS_MS = 30L * 24 * 60 * 60 * 1000
    private const val WIDE_SITES = 3

    /** Two readings of one close may differ by no more than this. */
    private const val SAME_CLOSE = 0.01

    /** An amount under this share of the company's market value, or else of a year's sales, is tiny for it. */
    private const val TINY_SHARE = 0.0001

    private const val CRORE = 1e7

    /** Below this an amount is a price or a payout per share, unless it is a fine or a loss. */
    private const val LAKH = 1e5

    /** @return the picks, newest first; empty when there is nothing to single out. */
    fun of(
        events: List<NewsEvent>,
        symbol: String,
        size: CompanySize?,
        nowMillis: Long,
        lexicon: SymbolLexicon = SeedSymbols.LEXICON,
    ): List<NewsEvent> {
        if (events.count { !it.minor } <= SHORT_LIST) return emptyList()
        val picks = events
            .filter { qualifies(it, symbol, size, nowMillis, lexicon) }
            .sortedWith(compareByDescending<NewsEvent> { score(it, size) }.thenByDescending { it.firstAt })
            .take(MAX)
        return if (picks.size < MIN) emptyList() else picks.sortedByDescending { it.firstAt }
    }

    /**
     * From the last close before the first session that could react to [event] to that session's close,
     * so it holds all of that day and says nothing of the cause.
     *
     * A finished day is read from its own two daily bars, or from a quote taken after its close. Null when
     * neither is at hand, or when the quote's previous close is not the bars', as after a split the bars do
     * not yet hold.
     */
    fun move(event: NewsEvent, dailyBars: List<Candle>, quote: DeskPayload?, nowMillis: Long): DayMove? {
        if (event.firstAt <= 0) return null
        var session = EarningsHistory.reactingSession(event.firstAt, MarketClock.ZONE)
        while (!MarketClock.isTradingDay(session)) session = session.plusDays(1)
        val today = dateOf(nowMillis)
        if (session > today) return null
        val phase = MarketClock.phase(nowMillis)
        // Before the open nothing has traded.
        if (session == today && phase == MarketPhase.PRE_OPEN) return null

        val closes = SessionCloses(ChartBars.closed(dailyBars, nowMillis), MarketClock.ZONE)
        val previous = MarketClock.sessionBefore(session)
        val ofSession = quote?.takeIf { it.timestampMillis?.let(::dateOf) == session }
        val base = closes.closeOn(previous)
        val quoted = ofSession?.previousClose
        if (base != null && quoted != null && abs(quoted / base - 1) > SAME_CLOSE) return null

        val nextDay = session != dateOf(event.firstAt)
        if (session == today && phase == MarketPhase.OPEN) {
            return ofSession?.changePercent?.let { DayMove(it, soFar = true, nextDay) }
        }
        val close = closes.closeOn(session)
        val percent = if (base != null && close != null) {
            (close - base) / base * 100.0
        } else {
            ofSession?.takeIf { it.timestampMillis!! >= MarketClock.closeMillis(session) }?.changePercent
        }
        return percent?.let { DayMove(it, soFar = false, nextDay) }
    }

    /** The figure for each of [picks] that has one, by key. */
    fun moves(picks: List<NewsEvent>, dailyBars: List<Candle>, quote: DeskPayload?, nowMillis: Long): Map<String, DayMove> =
        picks.mapNotNull { e -> move(e, dailyBars, quote, nowMillis)?.let { e.key to it } }.toMap()

    private fun dateOf(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    private fun qualifies(e: NewsEvent, symbol: String, size: CompanySize?, nowMillis: Long, lexicon: SymbolLexicon): Boolean {
        if (e.minor || e.firstAt <= 0 || nowMillis - e.firstAt > DAYS_MS || e.isBrokerCall) return false
        if (e.versions.any { it.feedKind == FeedKind.NSE_BOARD_MEETING || it.feedKind == FeedKind.NSE_CORP_ACTION }) return false
        val ours = e.versions.any { if (it.feedKind.isNse) symbol in it.tags else it.named.firstOrNull() == symbol }
        if (!ours) return false
        if (e.versions.all { !it.feedKind.isNse && DONE_TO_CUSTOMER.containsMatchIn(it.title) }) return false
        if (e.versions.all { !it.feedKind.isNse && (PAID_TO_ONE.containsMatchIn(it.title) || MANY_COMPANIES.containsMatchIn(it.title)) }) return false
        if (onlyTiny(e, size)) return false
        if (changesTheTop(e)) return true
        val kind = when {
            e.kind.isCompanyEvent -> true
            e.kind == Category.RESULTS -> e.versions.any { ResultHeadlines.isReport(it.title, it.detail) }
            e.kind == Category.POLICY || e.kind == Category.OTHER -> e.sites >= WIDE_SITES
            else -> false
        }
        return kind && (e.filings > 0 || e.sites >= MIN || e.versions.any { statesFigure(it, symbol, lexicon) })
    }

    private fun statesFigure(v: NewsVersion, symbol: String, lexicon: SymbolLexicon): Boolean {
        val facts = EventFacts.of(v, symbol, lexicon)
        return facts.money.isNotEmpty() || facts.percents.isNotEmpty() || facts.period != null
    }

    private fun textOf(v: NewsVersion) = if (v.feedKind.isNse) "${v.title}. ${v.detail.orEmpty()}" else v.title

    /** It states sums of rupees, and not one of them matters to a company of this size. */
    private fun onlyTiny(e: NewsEvent, size: CompanySize?): Boolean {
        if (e.kind == Category.DIVIDEND) return false
        val sums = e.versions.flatMap { v ->
            val text = textOf(v)
            val petty = PETTY.containsMatchIn(text)
            EventFacts.money(text).filter { it.currency != Currency.INR || petty || it.high >= LAKH }
        }
        val whole = size?.marketCapCrore ?: size?.annualSalesCrore
        val least = if (whole == null) CRORE else whole * CRORE * TINY_SHARE
        return sums.isNotEmpty() && sums.all { it.currency == Currency.INR && it.high < least }
    }

    /** A change of chief executive, managing director, finance chief or chairman. */
    private fun changesTheTop(e: NewsEvent) = e.versions.any { TOP_CHANGE.containsMatchIn(textOf(it)) }

    private fun score(e: NewsEvent, size: CompanySize?): Double {
        val sites = (1 + 0.1 * (e.sites - 1)).coerceIn(1.0, 1.5)
        val filing = if (e.filings > 0) 1.2 else 1.0
        val kind = if (changesTheTop(e)) maxOf(e.kind.weight, Category.ORDER_WIN.weight) else e.kind.weight
        return kind * sizeFactor(e, size) * sites * filing
    }
    /** The amount against the company's size, from the headline's story or else a filing's text. */
    private fun sizeFactor(e: NewsEvent, size: CompanySize?): Double {
        for (v in listOf(e.headline) + e.versions.filter { it.feedKind.isNse }) {
            val text = textOf(v)
            val lead = EventFacts.money(text).firstOrNull() ?: continue
            // The reading of sizes knows rupees only.
            if (lead.currency != Currency.INR) continue
            return when (FilingImpact.of(text, e.kind, size)?.tier) {
                FilingImpact.Tier.MAJOR -> 1.5
                FilingImpact.Tier.NOTABLE -> 1.2
                FilingImpact.Tier.MINOR -> 0.7
                null -> 1.0
            }
        }
        return 1.0
    }

    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private val PETTY = regex("\\b(?:penalt\\w+|fined?|fraud|loses?|lost|duped|cheated)\\b")

    private const val PERSON = "(?:man|woman|customer|depositor|account[\\s-]holder|card[\\s-]?holder|senior citizen|pensioner|" +
        "retiree|resident|techie|doctor|teacher|student|farmer|trader|businessman|couple|family)"
    private const val DONE_TO = "(?:loses?|lost|duped|cheated|defrauded|swindled|conned|robbed)"

    /** "Man loses money in a card fraud": the company is only where it happened. */
    private val DONE_TO_CUSTOMER = regex(
        "\\b$PERSON\\b[^.:;|]{0,50}?\\b$DONE_TO\\b|\\b(?:dupe[sd]?|cheat(?:s|ed)?|con(?:s|ned)?|rob(?:s|bed)?)\\s+(?:a\\s+|an\\s+)?(?:[\\w'’-]+\\s+){0,3}$PERSON\\b",
    )

    private const val TOP = "(?:ceo|cfo|md|managing director|chair(?:man|person)|chief (?:executive|financial)(?: officer)?)\\b"

    /** Words that may stand between a post and what its holder does: the holder's name and the like. */
    private const val HOLDER = "(?:[\\s,]+(?:(?-i:[A-Z][\\w.'’-]*)|to|will|has|is|be|set|&)){0,5}?[\\s,]+"

    /** The verb has to govern the post: "CEO names a priority" changes nobody. */
    private val TOP_CHANGE = regex(
        // "appoints CEO", "names her as the new CFO", "takes over as chairman".
        "\\b(?:(?:re-?)?appoint\\w*|names|named|elevat\\w+|hires?|hired|promot\\w+)\\s+(?:(?:the|a|its|new|next|interim)\\s+){0,3}$TOP|" +
            "\\b(?:(?:re-?)?appoint\\w*|names|named|elevat\\w+|hires?|hired|promot\\w+|takes? (?:charge|over)|succee\\w+|replaces?|" +
            "resign\\w*|quits?|retires?|steps? down|stepping down)\\b[^.;:|]{0,50}?\\bas\\s+(?:(?:(?:the|its|new|next|interim)|(?-i:[A-Z][\\w.'’-]*))\\s+){0,4}(?:(?:md|managing director)\\s*(?:&|and)\\s*)?$TOP|" +
            "\\b$TOP$HOLDER(?:resign\\w*|resignation|quits?|retir\\w+|steps? down|stepping down|replaced|exits?)\\b|" +
            "\\b(?:resignation|retirement|exit) of (?:(?:the|its)\\s+)?$TOP|" +
            "\\bnew\\s+(?:[\\w-]+\\s+)?$TOP|\\bsuccessor\\b.{0,40}\\b$TOP|\\b$TOP.{0,20}\\bsuccessor\\b",
    )

    /** A dividend told as one person's takings. */
    private val PAID_TO_ONE = regex(
        "\\b(?:grand(?:son|daughter|child\\w*)|son|daughter|wife|husband|widow|heir|toddler|founder|billionaire|investor)\\b" +
            "[^.;|]{0,60}?\\b(?:gets?|got|receiv\\w+|earn\\w*|pocket\\w*|takes? home)\\b[^.;|]{0,60}?\\bdividend",
    )

    /** An article on many companies, such as the year's listings. */
    private val MANY_COMPANIES = regex(
        "\\b(?:\\d{1,2}|two|three|four|five|six|seven|eight|nine|ten)\\s+(?:(?:biggest|largest|top|best|worst)\\s+)?(?:ipos|stocks)\\b|" +
            "\\bipos\\b|\\b(?:ipo|qip)\\s+(?:mop[\\s-]?up|mobili[sz]ation|collections?)\\b",
    )
}
