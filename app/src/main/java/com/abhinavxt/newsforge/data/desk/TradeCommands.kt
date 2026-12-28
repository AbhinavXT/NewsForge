package com.abhinavxt.newsforge.data.desk

import com.abhinavxt.newsforge.core.desk.DeskAnswer
import com.abhinavxt.newsforge.core.desk.DeskCommand
import com.abhinavxt.newsforge.core.desk.DeskLine
import com.abhinavxt.newsforge.core.desk.DeskProblem
import com.abhinavxt.newsforge.core.desk.DeskReply
import com.abhinavxt.newsforge.core.desk.Held
import com.abhinavxt.newsforge.core.desk.Mark
import com.abhinavxt.newsforge.core.desk.PaperNew
import com.abhinavxt.newsforge.core.desk.TradeAnswers
import com.abhinavxt.newsforge.core.desk.lastClose
import com.abhinavxt.newsforge.core.plan.LossLimit
import com.abhinavxt.newsforge.core.plan.OpenRisk
import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.PreTrade
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.ta.Studies
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.data.askLiveQuotes
import com.abhinavxt.newsforge.data.preTradeFacts
import com.abhinavxt.newsforge.di.AppContainer
import kotlinx.coroutines.flow.first
import java.time.Instant

/** Only paper trades and journal notes are written here; nothing reaches a broker. */
class TradeCommands(private val app: AppContainer) {
    private val lookup = DeskLookup(app)
    private val trading get() = app.tradingPreferences
    private val paperBook get() = app.paperRepository

    val handlers: Map<DeskCommand, DeskHandler> = mapOf(
        DeskCommand.SIZE to ::size,
        DeskCommand.LOG to { line -> ending(TradeAnswers.NOT_LOGGED) { log(line) } },
        DeskCommand.CLOSE to { line -> ending(TradeAnswers.NOT_CHANGED) { close(line) } },
        DeskCommand.JOURNAL to ::journal,
        DeskCommand.PAPER to ::paper,
        DeskCommand.PORTFOLIO to ::portfolio,
        DeskCommand.SIPS to ::sips,
        DeskCommand.AUTO to ::auto,
    )

    private suspend fun <T> ending(tail: String, block: suspend () -> T): T =
        try { block() } catch (e: DeskProblem) { throw DeskProblem("${e.message} $tail") }

    private fun say(answer: DeskAnswer) = DeskReply.Say(answer)

    private suspend fun mark(symbol: String): Mark = lookup.price(symbol).let { Mark(it.last, it.source, it.atMillis, it.quote) }

    private suspend fun markOrNull(symbol: String): Mark? = try { mark(symbol) } catch (e: DeskProblem) { null }

    /** One ask for all of them, then the quotes on hand; else the last stored close. */
    private suspend fun marks(symbols: Collection<String>): Map<String, Mark> {
        val wanted = symbols.distinct()
        val now = System.currentTimeMillis()
        val open = MarketClock.phase(now) == MarketPhase.OPEN
        if (open && wanted.isNotEmpty()) askLiveQuotes(app, wanted.take(MOST_ASKED))
        val session = day(sessionMillis(now))
        val bars = app.candleRepository.dailySeries(wanted, finalOnly = true).first()
        return wanted.mapNotNull { symbol ->
            val quote = app.quoteRepository.quotes().value[symbol]
            val last = quote?.ltp
            val at = quote?.timestampMillis
            val mark = if (last != null && at != null && day(at) >= session) {
                Mark(last, if (quote.isDelayed) "NSE" else "Zerodha", at, quote)
            } else {
                lastClose(bars[symbol.uppercase()].orEmpty(), now)?.let { (close, closedAt) -> Mark(close, "last close", closedAt) }
            }
            mark?.let { symbol to it }
        }.toMap()
    }

    private fun sessionMillis(now: Long) = if (MarketClock.phase(now) == MarketPhase.OPEN) now else MarketClock.lastCloseMillis(now)

    private suspend fun size(line: DeskLine.Run): DeskReply {
        val ask = TradeAnswers.size(line.args, line.command.usage)
        val symbol = lookup.symbol(ask.word, line.command.usage).symbol
        // Asked first, and finished bars only: a stored bar for today may be a mid-session copy.
        app.candleRepository.request(symbol, CandleInterval.DAY)
        val bars = app.candleRepository.dailyBars(symbol, upToLastClose = true)
        val settings = trading.current()
        return say(
            TradeAnswers.sized(
                symbol, ask, if (ask.entry == null) mark(symbol) else null, settings.riskRupees, settings.maxCapital,
                Studies.atr(bars).lastOrNull { it != null },
                LossLimit.reached(trading.journal.value, settings.dayLossLimit, System.currentTimeMillis()),
            ),
        )
    }

    private suspend fun log(line: DeskLine.Run): DeskReply {
        val ask = TradeAnswers.log(line.args, line.command.usage)
        val symbol = lookup.symbol(ask.word, line.command.usage).symbol
        val mark = markOrNull(symbol)
        TradeAnswers.checkNear(ask.price, symbol, mark)
        val settings = trading.current()
        val (plan, shares) = TradeAnswers.logPlan(ask, settings.riskRupees, settings.maxCapital)
        val warnings: Map<PreTrade, String> = plan?.let { PreTrade.check(it, ask.target, preTradeFacts(app, symbol)) }.orEmpty()
        val zerodha = app.kiteRepository.hasKeys
        return DeskReply.Change {
            ending(TradeAnswers.NOT_LOGGED) {
                val entry = TradeAnswers.entry(trading.journal.value, ask, symbol, shares, warnings.keys, System.currentTimeMillis())
                trading.addTrade(entry)
                TradeAnswers.logged(entry, warnings.values, ask, mark, zerodha)
            }
        }
    }

    private suspend fun close(line: DeskLine.Run): DeskReply {
        val (word, price) = TradeAnswers.close(line.args, line.command.usage)
        // A ticker or alias is settled first; never a fuzzy match.
        val known = TradeAnswers.looksLikeId(word, 'j') || trading.journal.value.any { it.symbol.equals(word, ignoreCase = true) }
        val key = if (known) word else lookup.symbol(word, line.command.usage).symbol
        val target = TradeAnswers.closing(trading.journal.value, key)
        val mark = markOrNull(target.symbol)
        TradeAnswers.checkNear(price, target.symbol, mark)
        val id = target.id
        return DeskReply.Change {
            ending(TradeAnswers.NOT_CHANGED) {
                // Read again: it may have been closed or deleted since, and closeTrade would overwrite it.
                val now = TradeAnswers.closing(trading.journal.value, "j$id")
                trading.closeTrade(now.id, price, System.currentTimeMillis())
                TradeAnswers.closed(now, price, checked = mark != null)
            }
        }
    }

    private suspend fun journal(line: DeskLine.Run): DeskReply {
        val entries = trading.journal.value
        val word = line.args.firstOrNull()
        if (line.args.size > 1 || word?.contains('=') == true) throw DeskProblem(line.command.usage)
        return say(
            when (word?.lowercase()) {
                null -> {
                    val open = entries.filter { it.open }.sortedByDescending { it.openedAtMillis }
                    val risk = OpenRisk.of(entries, trading.current().totalCapital, { SeedSymbols.SECTORS.sectorOf(it)?.label })
                    TradeAnswers.journal(entries, marks(open.map { it.symbol }), risk, System.currentTimeMillis())
                }
                "stats" -> TradeAnswers.journalStats(entries)
                "checks" -> TradeAnswers.journalChecks(entries)
                else -> {
                    // An imported trade can be in a stock that is neither listed nor held any more.
                    val symbol = entries.firstOrNull { it.symbol.equals(word, ignoreCase = true) }?.symbol
                        ?: lookup.symbol(word, line.command.usage).symbol
                    TradeAnswers.journalFor(entries, symbol, if (entries.any { it.open && it.symbol == symbol }) markOrNull(symbol) else null)
                }
            },
        )
    }

    private suspend fun paper(line: DeskLine.Run): DeskReply {
        val (startCash, trades) = paperBook.book.value
        val rest = line.args.drop(1)
        val word = line.args.firstOrNull()?.lowercase()
        if (word in setOf("orders", "stats", "fill", "queue")) TradeAnswers.noArgs(rest, line.command.usage)
        return when (word) {
            null -> say(TradeAnswers.paper(startCash, trades, marks(trades.filter { it.open && !it.pending }.map { it.symbol })))
            "orders" -> say(TradeAnswers.paperOrders(trades))
            "stats" -> say(TradeAnswers.paperStats(startCash, trades))
            "buy", "sell" -> ending(TradeAnswers.NOT_CHANGED) { place(TradeAnswers.paperNew(word == "buy", rest, line.command.usage), line.command.usage) }
            "close" -> ending(TradeAnswers.NOT_CHANGED) { paperClose(rest, line.command.usage) }
            "fill", "queue" -> say(DeskAnswer("Orders fill by themselves when prices update."))
            else -> throw DeskProblem(line.command.usage)
        }
    }

    private suspend fun place(new: PaperNew, usage: String): DeskReply {
        val symbol = lookup.symbol(new.word, usage).symbol
        val mark = mark(symbol)
        // After the price: that quote also says the series.
        val inBe = symbol in app.tradeToTrade(setOf(symbol))
        return DeskReply.Change {
            ending(TradeAnswers.NOT_CHANGED) {
                val (startCash, trades) = paperBook.book.value
                val trade = TradeAnswers.newTrade(startCash, trades, new, symbol, mark, trading.current().riskRupees, System.currentTimeMillis(), inBe)
                val cash = PaperBook.stats(startCash, trades, emptyMap()).cash
                paperBook.open(trade)
                TradeAnswers.placed(trade, cash - trade.cost, mark)
            }
        }
    }

    private suspend fun paperClose(args: List<String>, usage: String): DeskReply {
        val (word, quantity) = TradeAnswers.paperClose(args, usage)
        val trades = paperBook.book.value.second
        val known = TradeAnswers.looksLikeId(word, 't') || trades.any { it.symbol.equals(word, ignoreCase = true) }
        val target = TradeAnswers.paperTarget(trades, if (known) word else lookup.symbol(word, usage).symbol)
        val mark = if (target.pending) null else markOrNull(target.symbol)
        val inBe = app.tradeToTrade(setOf(target.symbol))
        return DeskReply.Change {
            ending(TradeAnswers.NOT_CHANGED) {
                val now = System.currentTimeMillis()
                val (t, shares) = TradeAnswers.paperExit(paperBook.book.value.second, target.id, quantity, mark, now, inBe)
                if (t.pending) {
                    paperBook.delete(t.id)
                    TradeAnswers.cancelled(t)
                } else {
                    // paperExit has refused a filled trade without a price.
                    paperBook.close(t.id, shares, mark!!.last, now, inBe)
                    TradeAnswers.paperClosed(t, shares, mark, now)
                }
            }
        }
    }

    private suspend fun portfolio(line: DeskLine.Run): DeskReply {
        TradeAnswers.noArgs(line.args, line.command.usage)
        val kite = app.kiteRepository
        val signedIn = kite.checkLogin()
        val started = System.currentTimeMillis()
        val failed = if (signedIn) kite.readAccount() else null
        val account = kite.account.value.takeIf { signedIn }
        val stored = app.holdingsRepository.holdings.value
        val marks = marks(account?.holdings?.map { it.symbol } ?: stored.map { it.symbol })
        val now = System.currentTimeMillis()
        // The day's move counts only from a quote of the session.
        fun change(symbol: String) = marks[symbol]?.quote?.changePercent

        if (account != null) {
            val held = account.holdings.map {
                Held(it.symbol, it.quantity.toDouble(), it.averagePrice.takeIf { a -> a > 0 }, it.lastPrice, change(it.symbol))
            }
            val note = TradeAnswers.accountNote(account.atMillis, started, failed)
            return say(TradeAnswers.portfolio(held, account.positions, account.free, note, sessionMillis(now), now))
        }
        val held = stored.map { h ->
            val m = marks[h.symbol]
            Held(h.symbol, h.quantity, h.averagePrice, m?.last, change(h.symbol), m?.atMillis?.takeIf { m.quote == null })
        }
        val why = when {
            !kite.hasKeys -> "Zerodha is not connected, so these are the holdings on the phone."
            !signedIn -> "Zerodha signed you out. This is the copy kept on the phone."
            else -> "Zerodha could not be read${failed?.let { ": $it" }.orEmpty()}. This is the copy kept on the phone."
        }
        val age = marks.values.mapNotNull { it.atMillis }.minOrNull()?.let { " Oldest price: ${TradeAnswers.time(it)}." }.orEmpty()
        return say(TradeAnswers.portfolio(held, emptyList(), null, why + age, sessionMillis(now), now))
    }

    private suspend fun sips(line: DeskLine.Run): DeskReply {
        TradeAnswers.noArgs(line.args, line.command.usage)
        val kite = app.kiteRepository
        if (!kite.checkLogin()) throw DeskProblem("SIPs come from Zerodha. Log in first.")
        val started = System.currentTimeMillis()
        val failed = kite.readAccount()
        val account = kite.account.value ?: throw DeskProblem("Zerodha could not be read${failed?.let { ": $it" } ?: "."}")
        val note = failed?.takeIf { account.atMillis < started }?.let { "Read ${TradeAnswers.time(account.atMillis)}; it could not be read just now." }
        return say(TradeAnswers.sips(account.sips, note))
    }

    private suspend fun auto(line: DeskLine.Run): DeskReply {
        TradeAnswers.noArgs(line.args, line.command.usage)
        app.autoTrader.show()
        return say(TradeAnswers.auto(app.autoTrader.page.value))
    }

    private fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    private companion object {
        const val MOST_ASKED = 30
    }
}
