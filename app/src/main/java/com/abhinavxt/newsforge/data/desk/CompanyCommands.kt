package com.abhinavxt.newsforge.data.desk

import com.abhinavxt.newsforge.core.calendar.CalendarGrouping
import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.calendar.ResultHeadlines
import com.abhinavxt.newsforge.core.desk.CompanyAnswers
import com.abhinavxt.newsforge.core.desk.DeskAnswer
import com.abhinavxt.newsforge.core.desk.DeskCommand
import com.abhinavxt.newsforge.core.desk.DeskLine
import com.abhinavxt.newsforge.core.desk.DeskProblem
import com.abhinavxt.newsforge.core.desk.DeskReply
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.Segments
import com.abhinavxt.newsforge.core.research.Shareholders
import com.abhinavxt.newsforge.core.research.Valuations
import com.abhinavxt.newsforge.core.news.BrokerShown
import com.abhinavxt.newsforge.core.news.brokerPrice
import com.abhinavxt.newsforge.data.asVersion
import com.abhinavxt.newsforge.data.restating
import com.abhinavxt.newsforge.di.AppContainer
import kotlinx.coroutines.flow.first
import java.time.Instant

class CompanyCommands(private val app: AppContainer) {
    private val lookup by lazy { DeskLookup(app) }

    val handlers: Map<DeskCommand, DeskHandler> = mapOf(
        DeskCommand.VAL to ::valuation,
        DeskCommand.FUND to ::fund,
        DeskCommand.RESULTS to ::results,
        DeskCommand.DIV to ::dividends,
        DeskCommand.PE to ::pe,
        DeskCommand.SEGMENTS to ::segments,
        DeskCommand.HOLDERS to ::holders,
        DeskCommand.INVESTOR to ::investor,
        DeskCommand.TARGETS to ::targets,
        DeskCommand.SCORE to ::score,
    )

    private suspend fun symbol(line: DeskLine.Run): String = lookup.symbol(line.args.firstOrNull(), line.command.usage).symbol

    private fun say(text: String, symbols: List<String>) = DeskReply.Say(DeskAnswer(text, symbols))

    private suspend fun fundamentals(symbol: String): Fundamentals =
        app.researchRepository.fundamentals(symbol) ?: throw DeskProblem(CompanyAnswers.screenerSilent(symbol))

    /** The newest price and where it is from; null when there is none, and the figure that needs it is left out. */
    private suspend fun price(symbol: String): Pair<Double, String>? = try {
        val p = lookup.price(symbol)
        p.last to listOfNotNull(p.source, p.atMillis?.let(CompanyAnswers::day)).joinToString(", ")
    } catch (e: DeskProblem) {
        null
    }

    private suspend fun valuation(line: DeskLine.Run): DeskReply {
        val s = symbol(line)
        val f = fundamentals(s)
        return say(CompanyAnswers.valuation(s, f, Valuations.of(f), Valuations.quality(f)), listOf(s))
    }

    private suspend fun fund(line: DeskLine.Run): DeskReply {
        val s = symbol(line)
        return say(CompanyAnswers.fundamentals(fundamentals(s)), listOf(s))
    }

    private suspend fun results(line: DeskLine.Run): DeskReply {
        val word = line.args.firstOrNull()
        val now = System.currentTimeMillis()
        if (word == null) return upcoming(EventType.RESULTS)
        if (word.equals("latest", ignoreCase = true)) {
            val mine = mine()
            val reports = app.repository.stories(mine.toList()).first()
                .map { it.article }
                .filter { it.publishedAt >= now - LATEST_MS && it.category == Category.RESULTS && ResultHeadlines.isReport(it.title, it.summary) }
                // A story naming several companies may be reporting any of them.
                .filter { it.symbols.singleOrNull() in mine }
                .sortedByDescending { it.publishedAt }
                .distinctBy { it.symbols.single() }
                .map { Triple(it.symbols.single(), it.publishedAt, it.title) }
            return say(CompanyAnswers.reported(reports), reports.map { it.first })
        }
        val s = symbol(line)
        val next = app.repository.eventsForSymbol(s).first()
            .filter { it.type == EventType.RESULTS && CalendarGrouping.daysAway(it.dateMillis, now) >= 0 }
            .minOfOrNull { it.dateMillis }
        return say(CompanyAnswers.results(s, app.researchRepository.fundamentals(s), next), listOf(s))
    }

    private suspend fun mine(): Set<String> =
        lookup.mine().ifEmpty { throw DeskProblem("You follow and hold no stocks yet.") }

    private suspend fun upcoming(type: EventType): DeskReply {
        val mine = mine()
        val events = app.repository.upcomingEvents().first()
            .filter { it.type == type && it.symbol in mine }.sortedBy { it.dateMillis }
        return say(CompanyAnswers.upcoming(type, events), events.map { it.symbol })
    }

    private suspend fun dividends(line: DeskLine.Run): DeskReply {
        if (line.args.isEmpty()) {
            return upcoming(EventType.DIVIDEND)
        }
        val s = symbol(line)
        val today = Instant.ofEpochMilli(System.currentTimeMillis()).atZone(MarketClock.ZONE).toLocalDate()
        val events = app.marketExtrasRepository.shareEvents(s, today.minusYears(1))
        val price = if (events?.payouts.isNullOrEmpty()) null else price(s)
        return say(CompanyAnswers.dividends(s, events, today, price), listOf(s))
    }

    private suspend fun pe(line: DeskLine.Run): DeskReply {
        val s = symbol(line)
        val f = fundamentals(s)
        val bars = app.strategyRepository.longBars(s)
        val range = Valuations.peRange(f, Valuations.monthEnds(bars))
        return say(CompanyAnswers.pe(s, f, range, bars.isNotEmpty()), listOf(s))
    }

    private suspend fun segments(line: DeskLine.Run): DeskReply {
        val s = symbol(line)
        app.segmentRepository.ensure(s)
        return say(CompanyAnswers.segments(s, Segments.table(app.segmentRepository.book.value[s].orEmpty())), listOf(s))
    }

    private suspend fun holders(line: DeskLine.Run): DeskReply {
        val s = symbol(line)
        app.shareholderRepository.ensure(s)
        return say(CompanyAnswers.holders(s, app.shareholderRepository.book.value[s].orEmpty()), listOf(s))
    }

    private suspend fun investor(line: DeskLine.Run): DeskReply {
        if (line.rest.isEmpty()) return say(CompanyAnswers.knownInvestors(), emptyList())
        val who = CompanyAnswers.investor(line.rest)
        app.shareholderRepository.load()
        val book = app.shareholderRepository.book.value
        val positions = Shareholders.positions(who, book)
        return say(CompanyAnswers.positions(who, positions, book.size), CompanyAnswers.shown(positions))
    }

    private suspend fun targets(line: DeskLine.Run): DeskReply {
        val entry = lookup.symbol(line.args.firstOrNull(), line.command.usage)
        val s = entry.symbol
        // The inputs the stock page reads, so both show the same figures. An open page takes the target
        // search's answer from the same copy.
        val seen = price(s)
        app.researchRepository.targetNews(s, entry.name)
        val events = app.priceEventsNow()
        val stored = app.repository.versionsForSymbol(s).first()
        val daily = app.candleRepository.dailyBars(s, upToLastClose = true)
        val web = app.researchRepository.webHeadlines.value[s]
        val now = System.currentTimeMillis()
        val shown = BrokerShown.of(
            s, stored, web?.news?.map { it.asVersion() }, web?.targets?.map { it.asVersion() }, app.lexicon(),
            brokerPrice(app.quoteRepository.quotes().value[s], daily, now), events?.restating(s), now,
            stale = web?.stale(now) == true,
        )
        val from = seen?.second.takeIf { seen?.first == shown.price }
        return say(CompanyAnswers.targets(s, shown, from), listOf(s))
    }

    private suspend fun score(line: DeskLine.Run): DeskReply {
        val s = symbol(line)
        val strength = app.strengthRepository
        return say(CompanyAnswers.score(s, strength.recorded() + strength.latest() + strength.marketScores.value, strength.history(s)), listOf(s))
    }

    private companion object {
        const val LATEST_MS = 3L * 24 * 60 * 60 * 1000
    }
}
