package com.abhinavxt.newsforge.data.desk

import com.abhinavxt.newsforge.core.desk.DeskCommand
import com.abhinavxt.newsforge.core.desk.DeskLine
import com.abhinavxt.newsforge.core.desk.DeskProblem
import com.abhinavxt.newsforge.core.desk.DeskReply
import com.abhinavxt.newsforge.core.desk.Seen
import com.abhinavxt.newsforge.core.desk.StockAnswers
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.scan.IndicatorAlerts
import com.abhinavxt.newsforge.core.ta.ChartBars
import com.abhinavxt.newsforge.core.ta.Timeframe
import com.abhinavxt.newsforge.di.AppContainer
import kotlinx.coroutines.flow.first

class StockCommands(private val app: AppContainer) {
    private val lookup = DeskLookup(app)

    val handlers: Map<DeskCommand, DeskHandler> = mapOf(
        DeskCommand.PRICE to ::price,
        DeskCommand.LEVELS to ::levels,
        DeskCommand.IND to ::indicators,
        DeskCommand.CONF to ::confluence,
        DeskCommand.CHART to ::chart,
        DeskCommand.EXIT to ::exit,
    )

    private suspend fun price(line: DeskLine.Run): DeskReply {
        val symbol = symbol(line)
        val price = lookup.price(symbol)
        // A live quote's gaps come from today's forming bar; a last close only from finished ones.
        val daily = if (price.quote == null) finalBars(symbol) else {
            app.candleRepository.request(symbol, CandleInterval.DAY)
            app.candleRepository.dailyBars(symbol)
        }
        return DeskReply.Say(StockAnswers.price(symbol, price.seen(), price.quote, daily, now()))
    }

    private suspend fun levels(line: DeskLine.Run): DeskReply {
        val symbol = symbol(line)
        val daily = finalBars(symbol)
        val five = bars(symbol, CandleInterval.FIVE_MINUTE)
        return DeskReply.Say(StockAnswers.levels(symbol, daily, five, priceOrNull(symbol)?.seen(), now()))
    }

    private suspend fun indicators(line: DeskLine.Run): DeskReply {
        val symbol = symbol(line)
        val frame = StockAnswers.frame(line.args.getOrNull(1))
            ?: throw DeskProblem("No such bar size. ${line.command.usage}")
        if (frame == Timeframe.DAY) {
            val (bars, upTo) = dayBars(symbol)
            return DeskReply.Say(StockAnswers.indicators(symbol, frame, bars, upTo))
        }
        val now = now()
        val bars = IndicatorAlerts.finishedBars(bars(symbol, frame.source), frame, now)
        val upTo = bars.lastOrNull()?.let { "bar ended ${StockAnswers.time(ChartBars.endMillis(it, frame), now)}" }.orEmpty()
        val hint = if (app.kiteRepository.hasHistory) "" else " Longer intraday history needs Zerodha."
        return DeskReply.Say(StockAnswers.indicators(symbol, frame, bars, upTo, hint))
    }

    private suspend fun confluence(line: DeskLine.Run): DeskReply {
        val symbol = symbol(line)
        val five = bars(symbol, CandleInterval.FIVE_MINUTE)
        val (daily, upTo) = dayBars(symbol)
        return DeskReply.Say(StockAnswers.confluence(symbol, five, daily, upTo))
    }

    private suspend fun chart(line: DeskLine.Run): DeskReply {
        val symbol = symbol(line)
        return DeskReply.Say(StockAnswers.chart(symbol, priceOrNull(symbol)?.seen(), now()))
    }

    private suspend fun exit(line: DeskLine.Run): DeskReply {
        val symbol = symbol(line)
        val price = lookup.price(symbol)
        return DeskReply.Say(
            StockAnswers.exit(
                symbol = symbol,
                daily = finalBars(symbol),
                seen = price.seen(),
                journal = app.tradingPreferences.journal.value.filter { it.symbol.equals(symbol, ignoreCase = true) },
                paper = app.paperRepository.book.value.second.filter { it.symbol.equals(symbol, ignoreCase = true) },
                now = now(),
            ),
        )
    }

    private suspend fun symbol(line: DeskLine.Run) = lookup.symbol(line.args.firstOrNull(), line.command.usage).symbol

    private suspend fun priceOrNull(symbol: String): DeskPrice? = try {
        lookup.price(symbol)
    } catch (_: DeskProblem) {
        null
    }

    private suspend fun dayBars(symbol: String): Pair<List<Candle>, String> {
        val price = priceOrNull(symbol)
        val daily = finalBars(symbol)
        return StockAnswers.dayBars(daily, price?.seen(), price?.quote, now())
    }

    /** Asked for first: a series a few days old would otherwise be read with sessions missing. */
    private suspend fun finalBars(symbol: String): List<Candle> {
        app.candleRepository.request(symbol, CandleInterval.DAY)
        return app.candleRepository.dailyBars(symbol, upToLastClose = true)
    }

    private suspend fun bars(symbol: String, interval: CandleInterval): List<Candle> {
        app.candleRepository.request(symbol, interval)
        return app.candleRepository.series(symbol, interval, app.candleRepository.keepMillis(interval)).first()
    }

    private fun DeskPrice.seen() = Seen(last, source, atMillis, quote?.timeKnown ?: true)

    private fun now() = System.currentTimeMillis()
}
