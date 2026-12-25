package com.abhinavxt.newsforge.data.desk

import com.abhinavxt.newsforge.core.desk.BoardSide
import com.abhinavxt.newsforge.core.desk.DeskAnswer
import com.abhinavxt.newsforge.core.desk.DeskCommand
import com.abhinavxt.newsforge.core.desk.DeskLine
import com.abhinavxt.newsforge.core.desk.DeskReply
import com.abhinavxt.newsforge.core.desk.NewsAnswers
import com.abhinavxt.newsforge.core.desk.NewsAnswers.Headline
import com.abhinavxt.newsforge.core.market.DeliveryHistory
import com.abhinavxt.newsforge.core.quote.CandleInterval
import com.abhinavxt.newsforge.core.ta.OrderBlocks
import com.abhinavxt.newsforge.data.NewsRepository
import com.abhinavxt.newsforge.data.model.ScoredArticle
import com.abhinavxt.newsforge.di.AppContainer
import kotlinx.coroutines.flow.first

class NewsCommands(private val app: AppContainer) {
    private val lookup = DeskLookup(app)

    val handlers: Map<DeskCommand, DeskHandler> = mapOf(
        DeskCommand.NEWS to say(::news),
        DeskCommand.SEARCH to say(::search),
        DeskCommand.INSIDER to say(::insider),
        DeskCommand.DELIV to say(::delivery),
        DeskCommand.OB to say(::orderBlock),
    )

    private fun say(answer: suspend (DeskLine.Run) -> DeskAnswer): DeskHandler = { DeskReply.Say(answer(it)) }

    private suspend fun news(line: DeskLine.Run): DeskAnswer {
        val entry = lookup.symbol(line.args.firstOrNull(), line.command.usage)
        var stories = app.repository.storiesForSymbol(entry.symbol).first().map(::headline)
        if (stories.size < 5) {
            val web = app.researchRepository.webNews(entry.symbol, entry.name)
                .map { Headline(it.title, it.source, it.publishedAtMillis) }
            stories = (stories + web).distinctBy { it.title.lowercase() }
        }
        return NewsAnswers.news(entry.symbol, stories, System.currentTimeMillis())
    }

    private suspend fun search(line: DeskLine.Run): DeskAnswer {
        val text = line.rest.trim()
        if (text.length < NewsRepository.MIN_SEARCH_CHARS) {
            return DeskAnswer("Search for what? ${line.command.usage}, at least ${NewsRepository.MIN_SEARCH_CHARS} characters.")
        }
        return NewsAnswers.search(text, app.repository.search(text).first().map(::headline))
    }

    private fun headline(s: ScoredArticle) =
        Headline(s.article.title, s.article.sourceName, s.article.publishedAt, s.article.symbols)

    private suspend fun insider(line: DeskLine.Run): DeskAnswer {
        val word = line.args.firstOrNull()
        if (word != null) {
            val symbol = lookup.symbol(word, line.command.usage).symbol
            val book = app.marketExtrasRepository.insiderBook(listOf(symbol))
            return NewsAnswers.insider(
                symbol, book.trades, book.unread.size, book.unopened.size, book.pledges[symbol],
                symbol in book.unanswered, symbol in book.pledgesUnanswered,
            )
        }
        val mine = lookup.mine()
        if (mine.isEmpty()) return DeskAnswer(NOTHING_OF_YOURS)
        val view = app.repository.watchlistView().first()
        val held = view.desk.keys + app.holdingsRepository.holdings.value.map { it.symbol }
        val checked = NewsAnswers.insiderStocks(held, mine)
        val book = app.marketExtrasRepository.insiderBook(checked)
        return NewsAnswers.insiderMine(
            checked, mine.size - checked.size, book.trades, book.unread, book.unopened, book.pledges,
            book.unanswered, book.pledgesUnanswered,
        )
    }

    /** NSE's files cover every stock at once, so neither form asks about one stock at a time. */
    private suspend fun delivery(line: DeskLine.Run): DeskAnswer {
        val symbol = line.args.firstOrNull()?.let { lookup.symbol(it, line.command.usage).symbol }
        val mine = if (symbol == null) lookup.mine() else emptySet()
        if (symbol == null && mine.isEmpty()) return DeskAnswer(NOTHING_OF_YOURS)
        val (day, spikes) = app.deliveryRepository.spikes(minRupees = 0.0, limit = Int.MAX_VALUE)
        if (day == null) return DeskAnswer("NSE's delivery files could not be read.")
        if (symbol == null) return NewsAnswers.deliveryMine(day, mine.size, spikes.filter { it.symbol in mine })
        val days = app.deliveryRepository.history(symbol)
        return NewsAnswers.delivery(symbol, DeliveryHistory.spike(symbol, days), days.size)
    }

    private suspend fun orderBlock(line: DeskLine.Run): DeskAnswer {
        val symbol = lookup.symbol(line.args.firstOrNull(), line.command.usage).symbol
        // As the stock page does: held bars may be some days old.
        app.candleRepository.request(symbol, CandleInterval.DAY)
        val daily = app.candleRepository.dailyBars(symbol)
        if (daily.size < MIN_BARS) return DeskAnswer("Needs $MIN_BARS daily bars; the phone has ${daily.size} for $symbol.", listOf(symbol))
        val price = lookup.price(symbol)
        val board = app.boardRepository.board.value
        val row = board?.let { b -> BoardSide.entries.firstNotNullOfOrNull { side -> b.rows(side).firstOrNull { it.symbol == symbol } } }
        return NewsAnswers.orderBlock(
            symbol, OrderBlocks.analyze(daily, price.last), price.last, price.source, price.atMillis, row, board?.takenAtMillis,
        )
    }

    private companion object {
        /** As the stock page asks before drawing zones. */
        const val MIN_BARS = 30
        const val NOTHING_OF_YOURS = "You follow and hold no stocks. `follow BEL` adds one."
    }
}
