package com.abhinavxt.newsforge.data.desk

import com.abhinavxt.newsforge.core.desk.BoardSide
import com.abhinavxt.newsforge.core.desk.DeskAnswer
import com.abhinavxt.newsforge.core.desk.DeskCommand
import com.abhinavxt.newsforge.core.desk.DeskLine
import com.abhinavxt.newsforge.core.desk.DeskProblem
import com.abhinavxt.newsforge.core.desk.DeskReply
import com.abhinavxt.newsforge.core.desk.ScanAnswers
import com.abhinavxt.newsforge.core.plan.StrategyRecord
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.data.NotEnoughMemory
import com.abhinavxt.newsforge.data.ScanRunner
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.di.AppContainer
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.coroutineContext

class ScanCommands(private val app: AppContainer) {
    private val lookup by lazy { DeskLookup(app) }
    private val runner by lazy {
        ScanRunner(app.repository, app.candleRepository, app.marketDataRepository, app.scanPreferences, app.factsRepository, app::priceEventsNow, files = app.scanFiles)
    }

    val handlers: Map<DeskCommand, DeskHandler> = mapOf(
        DeskCommand.BOARD to ::board,
        DeskCommand.SCAN to ::scan,
        DeskCommand.QUERY to ::query,
        DeskCommand.SIGNALS to ::signals,
        DeskCommand.COMPARE to ::compare,
    )

    private fun say(answer: DeskAnswer) = DeskReply.Say(answer)

    private suspend fun board(line: DeskLine.Run): DeskReply {
        val side = line.args.firstOrNull()?.let { typed ->
            BoardSide.entries.firstOrNull { it.name.equals(typed, ignoreCase = true) } ?: throw DeskProblem("Which side? ${line.command.usage}")
        }
        val board = app.boardRepository
        val loggedIn = app.kiteRepository.checkLogin()
        // Read first: starting a scan clears it.
        val failed = board.error.value
        var running: Pair<Int, Int>? = null
        if (loggedIn) {
            board.refreshIfStale()
            // The scan starts on the board's own thread; this is only long enough to see that it did.
            running = withTimeoutOrNull(SEEN_MS) { board.progress.filterNotNull().first() }?.let { it.done to it.total }
        }
        val error = board.error.value ?: failed
        return say(ScanAnswers.board(board.board.value, side, loggedIn, running, error, System.currentTimeMillis()))
    }

    private fun rules() = app.scanPreferences.current().custom + ScanRule.BUILT_IN + ScanRule.MOVES + ScanRule.SCREENS

    private suspend fun scan(line: DeskLine.Run): DeskReply {
        val all = rules()
        if (line.rest.isBlank()) return say(ScanAnswers.scanNames(all))
        val named = ScanAnswers.named(line.rest, all)
        return say(ran(named.joinToString(" and ") { it.name }, named))
    }

    private suspend fun query(line: DeskLine.Run): DeskReply {
        if (line.rest.isBlank()) throw DeskProblem("Which formula? ${line.command.usage}, such as `${line.command.example}`.")
        val query = when (val parsed = Formula.parse(line.rest)) {
            is Formula.Parsed.Ok -> parsed.query
            is Formula.Parsed.Error -> throw DeskProblem("${parsed.message}\nExample: `query rsi(14) > 70 and close > sma(200)`")
        }
        return say(ran("the formula", listOf(ScanRule("query", "Query", emptyList(), formula = query))))
    }

    private suspend fun ran(label: String, rules: List<ScanRule>): DeskAnswer {
        val (results, stored) = try {
            runner.run(rules).let { it to runner.bars(it.fresh.keys, finalOnly = true) }
        } catch (e: NotEnoughMemory) {
            throw DeskProblem(e.message!!)
        }
        val strength = rules.any { rule -> rule.formula?.facts.orEmpty().any { it in ScanResults.STRENGTH_FACTS } }
        // Asked again only when no stock got a figure, to tell a missing Nifty from short histories.
        val strengthUnread = strength && results.fresh.isNotEmpty() && results.fresh.values.none { it.strength } &&
            app.factsRepository.nifty().isEmpty()
        val answer = ScanAnswers.scan(label, rules, results, ScanAnswers.unfinished(results, stored), strengthUnread)
        if (app.scanPreferences.current().universe == ScanUniverse.ALL && !app.scanFiles.hasCompanyList()) {
            return answer.copy(text = "${answer.text}\nThe list of companies has not been read from NSE yet, so only followed stocks were scanned.")
        }
        // Without the index's list the run covers the followed stocks only, which must not pass for the index.
        val index = app.scanPreferences.current().universe.index
        if (index == null || app.scanPreferences.members(index).first.isNotEmpty()) return answer
        return answer.copy(text = "${answer.text}\nThe $index list could not be read, so only followed stocks were scanned.")
    }

    // Never flips(): it remembers what it saw, and the evening's notice would be lost.
    private suspend fun signals(line: DeskLine.Run): DeskReply {
        val watched = app.strategyRepository.watched.value
        if (watched.isEmpty()) return say(DeskAnswer(ScanAnswers.NO_STRATEGY))
        val word = line.args.firstOrNull()
        if (word != null) {
            val symbol = lookup.symbol(word, line.command.usage).symbol
            // Finished sessions only, fetched when the last one is missing.
            val bars = app.candleRepository.dailyBars(symbol, upToLastClose = true)
            return say(ScanAnswers.signalsFor(symbol, watched, bars))
        }
        val mine = lookup.mine().map { it.uppercase() }.toSet()
        val series = app.candleRepository.dailySeries(mine, finalOnly = true).first()
        val context = coroutineContext
        return say(ScanAnswers.signals(watched, mine, series) { context.ensureActive() })
    }

    private suspend fun compare(line: DeskLine.Run): DeskReply {
        val watched = app.strategyRepository.watched.value
        if (watched.isEmpty()) {
            val stocks = line.args.isNotEmpty() && line.args.all { isStock(it, line.command.usage) }
            return say(DeskAnswer(ScanAnswers.nothingToCompare(stocks)))
        }
        // The names the Paper screen tests on, on finished sessions.
        val symbols = app.holdingsRepository.symbols() + app.repository.watchlistSymbols().keys
        val series = app.candleRepository.dailySeries(symbols, finalOnly = true).first().values
        val records = StrategyRecord.of(watched, series, app.strategyPaperRepository.book.value.second, app.tradingPreferences.journal.value)
        return say(ScanAnswers.compare(ScanAnswers.comparing(line.rest, records), series))
    }

    private suspend fun isStock(word: String, usage: String): Boolean = try {
        lookup.symbol(word, usage)
        true
    } catch (_: DeskProblem) {
        false
    }

    private companion object {
        const val SEEN_MS = 500L
    }
}
