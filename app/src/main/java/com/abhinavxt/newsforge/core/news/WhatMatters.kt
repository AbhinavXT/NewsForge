package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.calendar.ResultHeadlines
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.EarningsHistory
import com.abhinavxt.newsforge.core.quote.SessionCloses
import com.abhinavxt.newsforge.core.quote.atClose
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.research.CompanySize
import com.abhinavxt.newsforge.core.research.FilingImpact
import com.abhinavxt.newsforge.core.ta.ChartBars
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import java.time.Instant

/** The stock's move on the day of an event; [soFar] while that session is still trading. */
data class DayMove(val percent: Double, val soFar: Boolean)

/** The few events of the last month worth seeing first. */
object WhatMatters {

    const val MAX = 5

    /** Fewer than this is no list at all. */
    private const val MIN = 2

    /** A list this short can be read whole, and the picks would only repeat it. */
    private const val SHORT_LIST = 5

    private const val DAYS_MS = 30L * 24 * 60 * 60 * 1000
    private const val WIDE_SITES = 3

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
            .filter { qualifies(it, symbol, nowMillis, lexicon) }
            .sortedWith(compareByDescending<NewsEvent> { score(it, size) }.thenByDescending { it.firstAt })
            .take(MAX)
        return if (picks.size < MIN) emptyList() else picks.sortedByDescending { it.firstAt }
    }

    /**
     * From the last close before the first session that could react to [event] to that session's close,
     * so it holds all of that day and says nothing of the cause. Null without the bars for it.
     *
     * @param todayPercent the quote's change, used while that session is trading.
     */
    fun move(event: NewsEvent, dailyBars: List<Candle>, todayPercent: Double?, nowMillis: Long): DayMove? {
        if (event.firstAt <= 0) return null
        var session = EarningsHistory.reactingSession(event.firstAt, MarketClock.ZONE)
        while (!MarketClock.isTradingDay(session)) session = session.plusDays(1)
        val today = dateOf(nowMillis)
        if (session > today) return null
        if (session == today) {
            when (MarketClock.phase(nowMillis)) {
                // Before the open the quote still tells of the day before.
                MarketPhase.PRE_OPEN -> return null
                MarketPhase.OPEN -> return todayPercent?.let { DayMove(it, soFar = true) }
                else -> Unit
            }
        }
        return SessionCloses(dailyBars, MarketClock.ZONE).move(session)?.let { DayMove(it, soFar = false) }
    }

    /**
     * The figure for each of [picks] that has one, by key.
     *
     * The bars are read as the chart draws them: the quote's session last, at the close once it is over.
     */
    fun moves(picks: List<NewsEvent>, dailyBars: List<Candle>, quote: DeskPayload?, nowMillis: Long): Map<String, DayMove> {
        if (picks.isEmpty()) return emptyMap()
        val live = atClose(quote, ChartBars.closed(dailyBars, nowMillis))
        val bars = ChartBars.withQuote(dailyBars, live)
        // An older quote's change is of another day.
        val today = live?.takeIf { it.timestampMillis?.let(::dateOf) == dateOf(nowMillis) }?.changePercent
        return picks.mapNotNull { e -> move(e, bars, today, nowMillis)?.let { e.key to it } }.toMap()
    }

    private fun dateOf(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    private fun qualifies(e: NewsEvent, symbol: String, nowMillis: Long, lexicon: SymbolLexicon): Boolean {
        if (e.minor || e.firstAt <= 0 || nowMillis - e.firstAt > DAYS_MS || e.isBrokerCall) return false
        if (e.versions.any { it.feedKind == FeedKind.NSE_BOARD_MEETING || it.feedKind == FeedKind.NSE_CORP_ACTION }) return false
        val ours = e.versions.any { if (it.feedKind.isNse) symbol in it.tags else it.named.firstOrNull() == symbol }
        if (!ours) return false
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

    private fun score(e: NewsEvent, size: CompanySize?): Double {
        val sites = (1 + 0.1 * (e.sites - 1)).coerceIn(1.0, 1.5)
        val filing = if (e.filings > 0) 1.2 else 1.0
        return e.kind.weight * sizeFactor(e, size) * sites * filing
    }

    /** The amount against the company's size, from the headline's story or else a filing's text. */
    private fun sizeFactor(e: NewsEvent, size: CompanySize?): Double {
        for (v in listOf(e.headline) + e.versions.filter { it.feedKind.isNse }) {
            val text = if (v.feedKind.isNse) "${v.title}. ${v.detail.orEmpty()}" else v.title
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
}
