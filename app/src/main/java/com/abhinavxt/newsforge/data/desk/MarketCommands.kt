package com.abhinavxt.newsforge.data.desk

import android.util.Log
import com.abhinavxt.newsforge.core.calendar.CalendarGrouping
import com.abhinavxt.newsforge.core.desk.DeskAnswer
import com.abhinavxt.newsforge.core.desk.DeskCommand
import com.abhinavxt.newsforge.core.desk.DeskLine
import com.abhinavxt.newsforge.core.desk.DeskProblem
import com.abhinavxt.newsforge.core.desk.DeskReply
import com.abhinavxt.newsforge.core.desk.MarketAnswers
import com.abhinavxt.newsforge.core.market.MarketMoods
import com.abhinavxt.newsforge.core.market.Rotation
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.research.Valuations
import com.abhinavxt.newsforge.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

class MarketCommands(private val app: AppContainer) {
    private val lookup = DeskLookup(app)

    val handlers: Map<DeskCommand, DeskHandler> = mapOf(
        DeskCommand.PREOPEN to say { preOpen() },
        DeskCommand.BRIEF to say { line -> line.args.firstOrNull()?.let { stockBrief(it) } ?: morningBrief() },
        DeskCommand.MARKET to say { market() },
        DeskCommand.MOVERS to say { MarketAnswers.movers(app.quoteRepository.movers().value, now()) },
        DeskCommand.SECTORS to say { sectors() },
        DeskCommand.FLOWS to say { flows() },
        DeskCommand.OPTIONS to say { options(it.args.firstOrNull()) },
        DeskCommand.CALENDAR to say { calendar(it.args.firstOrNull()) },
        DeskCommand.HOLIDAYS to say {
            app.holidayRepository.refresh()
            MarketAnswers.holidays(MarketClock.holidays, now())
        },
        DeskCommand.IPO to say { ipo(it.rest) },
        DeskCommand.HEALTH to say { health() },
    )

    private fun say(answer: suspend (DeskLine.Run) -> DeskAnswer): DeskHandler = { DeskReply.Say(answer(it)) }

    private fun now() = System.currentTimeMillis()

    /** One source of several: null when it fails or is slow, so the rest is still answered in time. */
    private suspend fun <T> part(block: suspend () -> T): T? = withTimeoutOrNull(PART_MILLIS) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("MarketCommands", e.javaClass.simpleName)
            null
        }
    }

    private suspend fun preOpen(): DeskAnswer {
        val start = now()
        val snapshot = app.marketDataRepository.refreshPreOpen()
        if (snapshot == null) {
            val unread = "NSE's pre-open list could not be read."
            return DeskAnswer(unread, shade = unread)
        }
        return MarketAnswers.preOpen(
            snapshot, lookup.mine(), app.tradingPreferences.journal.value, app.paperRepository.book.value.second,
            answered = snapshot.fetchedAtMillis >= start, now = now(),
        )
    }

    private suspend fun morningBrief(): DeskAnswer {
        val brief = app.morningBriefRepository.build(bounces = false)
            ?: throw DeskProblem("The brief could not be built: nothing could be read.")
        val mood = app.marketDataRepository.moodInputs().value
        val pricesRead = app.morningBriefRepository.pricesRead
        val missing = listOfNotNull(
            "the exchange's prices".takeIf { !pricesRead },
            "Gift Nifty".takeIf { app.marketDataRepository.overnightCue().value == null },
            "India VIX".takeIf { mood?.vix == null },
            "FII and DII flows".takeIf { mood?.flows.isNullOrEmpty() },
            "world markets".takeIf { app.marketExtrasRepository.globalCues().value.isEmpty() },
        )
        return MarketAnswers.brief(brief, missing, pricesRead, now())
    }

    private suspend fun stockBrief(word: String): DeskAnswer = coroutineScope {
        val symbol = lookup.symbol(word, DeskCommand.BRIEF.usage).symbol
        val price = async {
            part {
                val p = lookup.price(symbol)
                MarketAnswers.priceLine(symbol, p.last, p.quote?.changePercent, p.source, p.atMillis)
            }
        }
        val valuation = async {
            part {
                val f = app.researchRepository.fundamentals(symbol)
                if (f == null) "Screener.in did not answer." else Valuations.of(f)?.verdict ?: "the accounts are not enough for a fair value."
            }
        }
        val headlines = part {
            app.repository.storiesForSymbol(symbol).first().map { it.article }
                .sortedByDescending { it.publishedAt }.take(3)
                .map { MarketAnswers.headline(it.title, it.publishedAt) }
        }
        val next = part {
            CalendarGrouping.nextFor(symbol, app.repository.eventsForSymbol(symbol).first(), now())
                ?.let(MarketAnswers::event) ?: "none known."
        }
        val alerts = part {
            app.priceAlertRepository.armed().count { it.symbol == symbol } +
                app.indicatorAlertRepository.alerts.value.count { it.symbol == symbol && it.armed }
        }
        val trades = part {
            app.tradingPreferences.journal.value.filter { it.open && it.symbol == symbol }
                .map { MarketAnswers.openTrade("Logged", it.long, it.quantity, it.entry, it.stop.takeIf { _ -> it.hasStop }) } +
                app.paperRepository.book.value.second.filter { it.open && !it.pending && it.symbol == symbol }
                    .map { MarketAnswers.openTrade("Paper", it.long, it.quantity, it.entry, it.stop) }
        }
        MarketAnswers.stockBrief(symbol, price.await(), valuation.await(), headlines, next, alerts, trades)
    }

    private suspend fun market(): DeskAnswer {
        val data = app.marketDataRepository
        coroutineScope {
            async { part { data.refreshPulse() } }
            async { part { data.refreshMood() } }
            async { part { data.refreshCue() } }
        }
        val now = now()
        fun recent(at: Long) = MarketAnswers.recent(at, now)
        val pulse = data.pulse().value
        val mood = data.moodInputs().value
        // A live quote: one kept from an earlier read is no cue for this open.
        val cue = data.overnightCue().value?.takeIf { now - data.cueAtMillis <= MarketAnswers.RECENT_MILLIS }
        val breadth = app.quoteRepository.breadth().value?.takeIf { recent(it.atMillis) }
        val movers = app.quoteRepository.movers().value?.takeIf { recent(it.takenAtMillis) }
        val stats = pulse?.stats?.takeIf { recent(data.statsAtMillis) }
        val indices = pulse?.indices.orEmpty().takeIf { recent(data.indicesAtMillis) }.orEmpty()
        val vix = mood?.takeIf { recent(it.atMillis) }
        // Published once a day, so kept whenever they were read, and dated in the answer.
        val flows = mood?.flows.orEmpty()
        if (indices.isEmpty() && stats == null && breadth == null && vix?.vix == null && cue == null && flows.isEmpty()) {
            throw DeskProblem("The exchange's market figures could not be read.")
        }
        val reading = MarketMoods.read(
            MarketMoods.inputs(
                breadth, stats, movers, cue, vix?.vix, vix?.vixChange, flows,
                preOpen = MarketClock.phase(now) == MarketPhase.PRE_OPEN,
            ),
        )
        val missing = listOfNotNull(
            "the indices".takeIf { indices.isEmpty() },
            "exchange-wide breadth".takeIf { stats == null },
            "a recent index price list".takeIf { breadth == null || movers == null },
            "India VIX".takeIf { vix?.vix == null },
            "FII flows".takeIf { flows.isEmpty() },
            "Gift Nifty".takeIf { cue == null },
        )
        return MarketAnswers.market(
            reading, indices, data.indicesAtMillis.takeIf { indices.isNotEmpty() },
            flows.firstOrNull { it.category.contains("FII", ignoreCase = true) }?.date, missing, now,
        )
    }

    private suspend fun sectors(): DeskAnswer {
        val history = part { app.flowsRepository.rotation() }
        return MarketAnswers.sectors(
            app.quoteRepository.sectorBreadth().value.values, history, Rotation.SECTORS.size,
            app.flowsRepository.rotationAtMillis, now(),
        )
    }

    private suspend fun flows(): DeskAnswer {
        val start = now()
        part { app.flowsRepository.refreshFlows() }
        val read = app.marketDataRepository.moodInputs().value?.takeIf { it.atMillis >= start }?.flows?.isNotEmpty() == true
        return MarketAnswers.flows(app.flowsRepository.days.value, read)
    }

    private suspend fun options(word: String?): DeskAnswer {
        val index = word?.uppercase(Locale.ROOT) ?: "NIFTY"
        if (index !in INDICES) throw DeskProblem("Only for the three indices; a stock's chain is on its page.")
        val chain = app.marketDataRepository.optionChain(index) ?: throw DeskProblem("NSE did not answer.")
        return MarketAnswers.options(chain, now())
    }

    private suspend fun calendar(word: String?): DeskAnswer {
        val symbol = word?.let { lookup.symbol(it, DeskCommand.CALENDAR.usage).symbol }
        val events = if (symbol == null) app.repository.upcomingEvents() else app.repository.eventsForSymbol(symbol)
        val mine = if (symbol == null) lookup.mine() else emptySet()
        return MarketAnswers.calendar(events.first(), mine, symbol, now())
    }

    private suspend fun ipo(name: String): DeskAnswer {
        val board = app.ipoRepository.board() ?: throw DeskProblem("The IPO list could not be read.")
        return MarketAnswers.ipos(board.listings, board.source, board.fetchedAtMillis, name, now())
    }

    private suspend fun health(): DeskAnswer {
        val feeds = part {
            val states = app.repository.feedHealth().first().associateBy { it.feedId }
            app.repository.configuredFeeds().first().filter { it.enabled }.map { it to states[it.id] }
        }
        val stockList = part { app.instrumentRepository.lastRefreshedAt() to true }
        val zerodha = part {
            val kite = app.kiteRepository
            when {
                !kite.hasKeys -> "no key set up."
                !kite.checkLogin() -> "signed out."
                kite.historyRefusedToday -> "signed in; price history refused today."
                kite.hasHistory -> "signed in; price history arriving."
                else -> "signed in."
            }
        }
        return MarketAnswers.health(
            MarketAnswers.Health(
                feeds = feeds?.size,
                failing = feeds.orEmpty().filter { (_, s) -> (s?.consecutiveFailures ?: 0) > 0 }
                    .map { (f, s) -> f.name to s?.lastSuccessAt },
                zerodha = zerodha,
                liveWatch = part { app.watchPreferences.enabled },
                alerts = part { app.alertPreferences.enabled },
                stockListRead = stockList != null,
                stockListAt = stockList?.first,
            ),
            now(),
        )
    }

    private companion object {
        /** Under the commands' 45 seconds, with room for the rest of the answer. */
        const val PART_MILLIS = 35_000L
        val INDICES = setOf("NIFTY", "BANKNIFTY", "FINNIFTY")
    }
}
