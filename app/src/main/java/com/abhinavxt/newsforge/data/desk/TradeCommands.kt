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
import com.abhinavxt.newsforge.core.plan.PaperAsk
import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.PaperOrder
import com.abhinavxt.newsforge.core.plan.PaperOrders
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

    private suspend fun mark(symbol: String): Mark = lookup.price(symbol).let { Mark(it.last, it.source, it.atMillis) }

    private suspend fun markOrNull(symbol: String): Mark? = try { mark(symbol) } catch (e: DeskProblem) { null }

    private suspend fun marks(symbols: Collection<String>): Map<String, Mark> =
        symbols.distinct().take(MOST_PRICED).mapNotNull { s -> markOrNull(s)?.let { s to it } }.toMap()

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
        val known = TradeAnswers.idDigits(word, 'j') != null || trading.journal.value.any { it.symbol.equals(word, ignoreCase = true) }
        val key = if (known) word else lookup.symbol(word, line.command.usage).symbol
        val target = TradeAnswers.closing(trading.journal.value, key)
        TradeAnswers.checkNear(price, target.symbol, markOrNull(target.symbol))
        val id = target.id
        return DeskReply.Change {
            ending(TradeAnswers.NOT_CHANGED) {
                // Read again: it may have been closed or deleted since, and closeTrade would overwrite it.
                val now = TradeAnswers.closing(trading.journal.value, "j$id")
                trading.closeTrade(now.id, price, System.currentTimeMillis())
                TradeAnswers.closed(now, price)
            }
        }
    }

    private suspend fun journal(line: DeskLine.Run): DeskReply {
        val entries = trading.journal.value
        val word = line.args.firstOrNull()
        if (line.args.size > 1) throw DeskProblem(line.command.usage)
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
        if (word in setOf("orders", "stats") && rest.isNotEmpty()) throw DeskProblem(line.command.usage)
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
        return DeskReply.Change {
            ending(TradeAnswers.NOT_CHANGED) {
                val now = System.currentTimeMillis()
                val (startCash, trades) = paperBook.book.value
                val cash = PaperBook.stats(startCash, trades, emptyMap()).cash
                var id = now
                while (trades.any { it.id == id }) id++
                // An old close cannot fill a market order, so with no live price it only waits.
                val open = MarketClock.phase(now) == MarketPhase.OPEN && mark.source != "last close"
                val ask = PaperAsk(symbol, new.long, mark.last, new.quantity, new.stop, new.target, new.limit, new.trail, new.intraday)
                val order = PaperOrders.place(ask, cash, PaperOrders.riskRupees(trading.current().riskRupees), open, now)
                val trade = when (order) {
                    is PaperOrder.Bad -> throw DeskProblem(order.why)
                    is PaperOrder.Ok -> order.trade.copy(id = id)
                }
                TradeAnswers.checkRepeat(trades, trade)
                paperBook.open(trade)
                TradeAnswers.placed(trade, cash - trade.cost, mark)
            }
        }
    }

    private suspend fun paperClose(args: List<String>, usage: String): DeskReply {
        val (word, quantity) = TradeAnswers.paperClose(args, usage)
        val trades = paperBook.book.value.second
        val known = TradeAnswers.idDigits(word, 't') != null || trades.any { it.symbol.equals(word, ignoreCase = true) }
        val target = TradeAnswers.paperTarget(trades, if (known) word else lookup.symbol(word, usage).symbol)
        val mark = if (target.pending) null else markOrNull(target.symbol)
        return DeskReply.Change {
            ending(TradeAnswers.NOT_CHANGED) {
                val t = TradeAnswers.paperTarget(paperBook.book.value.second, "t${target.id}")
                if (quantity != null && (t.pending || quantity > t.quantity)) {
                    throw DeskProblem(if (t.pending) "A waiting order is cancelled whole; leave out qty=." else "Only ${t.quantity} shares are open.")
                }
                if (t.pending) {
                    paperBook.delete(t.id)
                    TradeAnswers.cancelled(t)
                } else {
                    val now = System.currentTimeMillis()
                    if (MarketClock.phase(now) != MarketPhase.OPEN) throw DeskProblem("The market is shut.")
                    val price = mark?.takeIf { it.source != "last close" } ?: throw DeskProblem("No live price for ${t.symbol}.")
                    val shares = quantity ?: t.quantity
                    paperBook.close(t.id, shares, price.last, now)
                    TradeAnswers.paperClosed(t, shares, price, now)
                }
            }
        }
    }

    private suspend fun portfolio(line: DeskLine.Run): DeskReply {
        val kite = app.kiteRepository
        val signedIn = kite.checkLogin()
        val failed = if (signedIn) kite.refresh() else null
        val account = kite.account.value.takeIf { signedIn }
        val stored = app.holdingsRepository.holdings.value
        val symbols = account?.holdings?.map { it.symbol } ?: stored.map { it.symbol }
        val now = System.currentTimeMillis()
        val open = MarketClock.phase(now) == MarketPhase.OPEN
        if (open) askLiveQuotes(app, symbols.distinct().take(MOST_PRICED))
        // Today's move counts only from a quote of this session.
        val session = day(if (open) now else MarketClock.lastCloseMillis(now))
        fun quote(symbol: String) = app.quoteRepository.quotes().value[symbol]?.takeIf { q -> q.timestampMillis?.let { day(it) >= session } == true }

        if (account != null) {
            val held = account.holdings.map {
                Held(it.symbol, it.quantity.toDouble(), it.averagePrice.takeIf { a -> a > 0 }, it.lastPrice, quote(it.symbol)?.changePercent)
            }
            val note = "From Zerodha, read ${TradeAnswers.time(account.atMillis)}." +
                failed?.let { " It could not be read just now: $it" }.orEmpty()
            return say(TradeAnswers.portfolio(held, account.positions, account.free, note))
        }
        // One read for all, finished bars only; no request per holding, so each close is shown with its date.
        val bars = app.candleRepository.dailySeries(symbols, finalOnly = true).first()
        var oldest: Long? = null
        val held = stored.map { h ->
            val q = quote(h.symbol)
            val close = if (q?.ltp != null) null else lastClose(bars[h.symbol.uppercase()].orEmpty(), now)
            val at = if (q?.ltp != null) q.timestampMillis else close?.second
            if (at != null) oldest = minOf(at, oldest ?: at)
            Held(h.symbol, h.quantity ?: 0.0, h.averagePrice, q?.ltp ?: close?.first, q?.changePercent, close?.second)
        }
        val why = when {
            !kite.hasKeys -> "Zerodha is not connected, so these are the holdings on the phone."
            !signedIn -> "Zerodha signed you out. This is the copy kept on the phone."
            else -> "Zerodha could not be read${failed?.let { ": $it" }.orEmpty()}. This is the copy kept on the phone."
        }
        val age = oldest?.let { " Oldest price: ${TradeAnswers.time(it)}." }.orEmpty()
        return say(TradeAnswers.portfolio(held, emptyList(), null, why + age))
    }

    private suspend fun sips(line: DeskLine.Run): DeskReply {
        val kite = app.kiteRepository
        if (!kite.checkLogin()) throw DeskProblem("SIPs come from Zerodha. Log in first.")
        val failed = kite.refresh()
        val account = kite.account.value ?: throw DeskProblem("Zerodha could not be read${failed?.let { ": $it" } ?: "."}")
        val note = failed?.let { "Read ${TradeAnswers.time(account.atMillis)}; it could not be read just now." }
        return say(TradeAnswers.sips(account.sips, note))
    }

    private suspend fun auto(line: DeskLine.Run): DeskReply {
        app.autoTrader.show()
        return say(TradeAnswers.auto(app.autoTrader.page.value))
    }

    private fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    private companion object {
        const val MOST_PRICED = 30
    }
}
