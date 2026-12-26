package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.assist.AskContext
import com.abhinavxt.newsforge.core.plan.StrategyRecord
import com.abhinavxt.newsforge.core.plan.TradeRecord
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.PriceAlerts
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.EventGaps
import com.abhinavxt.newsforge.core.scan.LeftOut
import com.abhinavxt.newsforge.core.scan.ScanHit
import com.abhinavxt.newsforge.core.scan.ScanResults
import com.abhinavxt.newsforge.core.scan.ScanRule
import com.abhinavxt.newsforge.core.strategy.Watched
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The words of the scan, board and strategy commands. */
object ScanAnswers {
    private const val SHOWN = 15
    private const val BOARD_ROWS = 8
    private const val NAMED = 6
    /** Sessions a strategy needs before it has a side, as the evening check does. */
    const val STRATEGY_BARS = 60

    private val DATE = DateTimeFormatter.ofPattern("d MMM", Locale.US).withZone(MarketClock.ZONE)
    private val TIME = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.US).withZone(MarketClock.ZONE)

    private fun date(millis: Long) = DATE.format(Instant.ofEpochMilli(millis))

    /** Names whose newest bar is later than the newest one [stored]: only final bars are ever written down. */
    fun unfinished(results: ScanResults, stored: Map<String, List<Candle>>): Set<String> = results.fresh.filter { (symbol, fresh) ->
        val kept = stored[symbol]?.lastOrNull()?.openTimeMillis
        symbol !in results.paged && (kept == null || day(kept) < day(fresh.lastMillis))
    }.keys

    private fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    // Scans

    fun scanNames(rules: List<ScanRule>): DeskAnswer {
        fun line(label: String, of: List<ScanRule>) = if (of.isEmpty()) null else "$label: ${of.joinToString(", ") { it.name }}."
        return DeskAnswer(
            listOfNotNull(
                "Name one or more scans: `scan breakout`. A stock must pass all of them.",
                line("Yours", rules.filter { it.custom }),
                line("Combined", ScanRule.PRESETS),
                line("Single", rules.filter { it.id in singles }),
                line("Big moves", ScanRule.MOVES),
                line("On the accounts", ScanRule.SCREENS),
            ).joinToString("\n"),
        )
    }

    private val singles = ScanRule.BUILT_IN.map { it.id }.toSet() - ScanRule.PRESETS.map { it.id }.toSet()

    private fun plain(text: String) = text.lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+")).filter { it.isNotEmpty() }.joinToString(" ")

    /** The scans named in [typed], the longest name winning at each word; a [DeskProblem] for a word that starts none. */
    fun named(typed: String, rules: List<ScanRule>): List<ScanRule> {
        val byName = LinkedHashMap<String, ScanRule>()
        // A reader's own scan wins over a built-in one of the same name, as it comes first.
        for (rule in rules) {
            val tail = if (rule.custom) "" else rule.id.substringAfter(':')
            for (name in listOf(rule.name, tail)) if (plain(name).isNotEmpty()) byName.putIfAbsent(plain(name), rule)
        }
        val words = plain(typed).split(' ').filter { it.isNotEmpty() }
        val found = ArrayList<ScanRule>()
        var from = 0
        while (from < words.size) {
            val to = (words.size downTo from + 1).firstOrNull { words.subList(from, it).joinToString(" ") in byName }
                ?: throw DeskProblem(noScan(words.drop(from).joinToString(" "), rules))
            found += byName.getValue(words.subList(from, to).joinToString(" "))
            from = to
        }
        return found.distinct()
    }

    private fun noScan(typed: String, rules: List<ScanRule>): String {
        fun pairs(s: String) = plain(s).replace(" ", "").windowed(2).toSet()
        val asked = pairs(typed)
        val near = rules.map { it.name to pairs(it.name).let { own -> 2.0 * own.intersect(asked).size / (own.size + asked.size).coerceAtLeast(1) } }
            .filter { it.second >= 0.4 }.sortedByDescending { it.second }.take(3).map { it.first }
        val meant = if (near.isEmpty()) "" else " Nearest: ${near.joinToString(", ")}."
        return "No scan called \"$typed\".$meant `scan` lists them."
    }

    /** Stocks passing every one of [rules], in the first one's order. */
    fun passing(rules: List<ScanRule>, results: ScanResults): List<ScanHit> {
        val lists = rules.map { results.hits[it.id].orEmpty() }
        val others = lists.drop(1).map { list -> list.associateBy { it.symbol } }
        return lists.first().mapNotNull { hit ->
            val also = others.map { it[hit.symbol] ?: return@mapNotNull null }
            hit.copy(streak = (also.map { it.streak } + hit.streak).min(), bonusUnchecked = (also + hit).any { it.bonusUnchecked })
        }
    }

    /**
     * [unfinished] are names whose newest bar may not be the close; [strengthUnread] that a rule
     * asked for relative strength and the Nifty's closes could not be read.
     */
    fun scan(
        label: String,
        rules: List<ScanRule>,
        results: ScanResults,
        unfinished: Set<String> = emptySet(),
        strengthUnread: Boolean = false,
    ): DeskAnswer {
        if (results.universe == 0) return DeskAnswer("No stocks to scan. Follow some, or choose an index on the Scans screen.")
        val accounts = rules.any { it.needsAccounts }
        val known = if (accounts) " Accounts known for ${results.withAccounts} of ${results.universe}." else ""
        val unread = "Relative strength could not be read: the Nifty's closes did not arrive."
        if (results.fresh.isEmpty()) {
            return DeskAnswer("No recent price history on the phone for the ${counted(results.universe, "stock")} to scan, so nothing could be scanned. It fills in with syncs.$known")
        }
        val newest = results.sessionMillis
        val leftOut = LeftOut.note(results.leftOut(rules))
        val hits = passing(rules, results)
        if (rules.any { it.unreadable != null }) return DeskAnswer("$label: ${ScanResults.UNREADABLE}")
        val unheld = results.nameNote(rules)
        val lacked = results.gapNote(rules)
        // An "or" can pass a stock that could not be judged on every part.
        val judged = maxOf(results.judged(rules), hits.size)
        if (judged == 0) {
            val why = results.missingNote(rules) ?: if (strengthUnread) unread else lacked ?: "They lack the recent history or company accounts it needs."
            return DeskAnswer("None of the ${counted(results.universe, "stock")} could be judged on $label. ${unheld?.let { "$it " }.orEmpty()}${leftOut?.let { "$it " }.orEmpty()}$why$known")
        }
        val shown = hits.take(SHOWN)
        val rows = shown.map { hit ->
            val change = hit.changePercent?.let { " ${AskContext.pct(it)}" }.orEmpty()
            val age = when {
                hit.symbol in results.paged -> " (company page, ${date(hit.barMillis)})"
                rules.any { it.noStreak } -> ""
                else -> ", ${hit.streak} ${if (hit.streak == 1) "day" else "days"}" +
                    if (newest != null && date(hit.barMillis) != date(newest)) " (to ${date(hit.barMillis)})" else ""
            }
            "${hit.symbol} ${PriceAlerts.rupees(hit.close)}$change$age${if (hit.bonusUnchecked) ", ${EventGaps.UNCHECKED}" else ""}"
        }
        val head = when (hits.size) {
            0 -> "No stock passes $label."
            1 -> "1 stock passes $label."
            else -> "${hits.size} stocks pass $label."
        }
        val more = (hits.size - shown.size).takeIf { it > 0 }?.let { "and $it more" }
        val partial = if (unfinished.isEmpty()) null else "Some newest bars were read before they were final, so they may not be the close."
        val foot = listOfNotNull(
            newest?.let { "Bars to ${date(it)}." },
            partial,
            "$judged of ${counted(results.universe, "stock")} could be judged.",
            leftOut,
            lacked,
            unheld,
            unread.takeIf { strengthUnread },
        ).joinToString(" ") + known
        return DeskAnswer((listOf(head) + rows + listOfNotNull(more, foot)).joinToString("\n"), shown.map { it.symbol })
    }

    // Board

    /** [running] is (read, to read) while a scan is under way; (0, 0) before the list is known. */
    fun board(
        held: BoardSnapshot?,
        side: BoardSide?,
        loggedIn: Boolean,
        running: Pair<Int, Int>?,
        error: String?,
        nowMillis: Long,
    ): DeskAnswer {
        val scanning = running?.let { (done, total) ->
            val far = if (total > 0) " ($done of $total read)" else ""
            "A new scan has started$far; send `board` again in a few minutes."
        }
        if (held == null) {
            val why = when {
                !loggedIn -> "The Board needs a Zerodha login."
                scanning != null -> listOfNotNull("No board yet. $scanning", error?.let { "The last try: $it" }).joinToString("\n")
                else -> error ?: "No board yet. Send `board` again in a few minutes."
            }
            return DeskAnswer(why)
        }
        val at = held.takenAtMillis
        val age = if (at == null) "at an unknown time" else "${TIME.format(Instant.ofEpochMilli(at))} (${ago(nowMillis - at)})"
        val session = if (held.live) "during the session" else "on a closed session"
        val lines = ArrayList<String>()
        lines += "Board scanned $age, $session: ${held.bullCount} bullish, ${held.bearCount} bearish, ${held.choppyCount} choppy."
        val symbols = ArrayList<String>()
        for (s in if (side == null) BoardSide.entries else listOf(side)) {
            val rows = held.rows(s).take(BOARD_ROWS)
            lines += if (rows.isEmpty()) "${s.label}: none." else "${s.label}:"
            for (row in rows) {
                val price = row.ltp?.let { " ${PriceAlerts.rupees(it)}" }.orEmpty()
                val change = row.changePercent?.let { " ${AskContext.pct(it)}" }.orEmpty()
                lines += "${row.rank}. ${row.symbol} score ${row.score},$price$change"
                symbols += row.symbol
            }
        }
        if (!loggedIn) {
            lines += "The Board needs a Zerodha login to scan again."
        } else {
            scanning?.let { lines += it }
            error?.let { lines += "The last try: $it" }
        }
        return DeskAnswer(lines.joinToString("\n"), symbols)
    }

    private fun ago(millis: Long): String {
        val minutes = (millis / 60_000).coerceAtLeast(0)
        return when {
            minutes < 60 -> "$minutes min ago"
            minutes < 48 * 60 -> "${minutes / 60} h ago"
            else -> "${minutes / (24 * 60)} days ago"
        }
    }

    // Strategies

    const val NO_STRATEGY = "You follow no strategy. Add one in the Strategy tester."

    /** The first bar of the run that reaches the newest one, and whether it is in; null with too little history. */
    private fun side(watched: Watched, bars: List<Candle>): Pair<Boolean, String>? {
        if (bars.size < STRATEGY_BARS) return null
        val held = watched.strategy.positions(bars, watched.params)
        val now = held.last()
        val start = held.indexOfLast { it != now } + 1
        val since = if (start == 0) "since before ${date(bars.first().openTimeMillis)}" else "since ${date(bars[start].openTimeMillis)}"
        return now to since
    }

    /** One stock: each strategy's side. [bars] are finished sessions only. */
    fun signalsFor(symbol: String, watched: List<Watched>, bars: List<Candle>): DeskAnswer {
        if (watched.isEmpty()) return DeskAnswer(NO_STRATEGY)
        if (bars.size < STRATEGY_BARS) {
            return DeskAnswer("$symbol needs $STRATEGY_BARS daily bars for a strategy; the phone has ${bars.size}.", listOf(symbol))
        }
        val lines = watched.map { w ->
            val (held, since) = side(w, bars)!!
            "${w.title}: ${if (held) "in" else "out"} $since"
        }
        val head = "$symbol at the close of ${date(bars.last().openTimeMillis)}:"
        return DeskAnswer((listOf(head) + lines).joinToString("\n"), listOf(symbol))
    }

    /** Which of [symbols] each strategy is in. [series] holds finished sessions only. */
    fun signals(watched: List<Watched>, symbols: Set<String>, series: Map<String, List<Candle>>, checkpoint: () -> Unit = {}): DeskAnswer {
        if (watched.isEmpty()) return DeskAnswer(NO_STRATEGY)
        if (symbols.isEmpty()) return DeskAnswer("You follow and hold no stocks. `follow BEL` adds one, or ask `signals BEL`.")
        val judged = series.filter { it.key in symbols && it.value.size >= STRATEGY_BARS }
        if (judged.isEmpty()) return DeskAnswer("None of your ${counted(symbols.size, "stock")} has $STRATEGY_BARS daily bars on the phone yet.")
        val newest = judged.values.maxOf { it.last().openTimeMillis }
        val named = ArrayList<String>()
        val lines = watched.map { w ->
            val inside = judged.entries.sortedBy { it.key }.mapNotNull { (symbol, bars) ->
                checkpoint()
                val (held, since) = side(w, bars)!!
                if (held) Triple(symbol, since, bars.last().openTimeMillis) else null
            }
            val shown = inside.take(NAMED)
            named += shown.map { it.first }
            val list = shown.joinToString("; ") { (symbol, since, last) ->
                "$symbol $since" + if (date(last) != date(newest)) " (bars to ${date(last)})" else ""
            }
            val more = if (inside.size > shown.size) "; and ${inside.size - shown.size} more" else ""
            "${w.title}: in on ${inside.size} of ${judged.size}" + if (inside.isEmpty()) "." else ": $list$more"
        }
        val missing = (symbols.size - judged.size).takeIf { it > 0 }?.let { "$it of yours have too little history." }
        val foot = listOfNotNull("At the close of ${date(newest)}.", missing).joinToString(" ")
        return DeskAnswer((lines + foot).joinToString("\n"), named)
    }

    /** The records [typed] asks for; all of them when it is blank. */
    fun comparing(typed: String, records: List<StrategyRecord>): List<StrategyRecord> {
        val asked = plain(typed)
        if (asked.isEmpty()) return records
        return records.filter { asked in plain(it.title) }.ifEmpty {
            throw DeskProblem(
                "$COMPARE_STOCKS " +
                    "Your strategies: ${records.joinToString(", ") { it.title }}.",
            )
        }
    }

    private const val COMPARE_STOCKS = "compare checks a strategy against its test. To compare stocks, use the Compare screen."

    /** The answer with no strategy followed; [stocks] is whether the words typed were all stocks. */
    fun nothingToCompare(stocks: Boolean): String =
        if (stocks) COMPARE_STOCKS else "You follow no strategy, so there is nothing to compare."

    fun compare(records: List<StrategyRecord>, series: Collection<List<Candle>>): DeskAnswer {
        fun column(label: String, r: TradeRecord?) =
            "$label: " + if (r == null) "no closed trades" else "${counted(r.trades, "trade")}, ${r.winPercent.toInt()}% won, ${AskContext.pct(r.averagePercent)} a trade"
        val blocks = records.map { r ->
            listOf("${r.title}: ${r.verdict}", column("Test", r.backtest), column("Paper", r.paper), column("Yours", r.live)).joinToString("\n")
        }
        val newest = series.mapNotNull { it.lastOrNull()?.openTimeMillis }.maxOrNull()
        val tested = if (newest == null) {
            "No price history on the phone for your stocks, so nothing was tested."
        } else {
            "Tested on ${series.size} of your stocks, bars to ${date(newest)}."
        }
        val charges = "Test and Paper are after charges; Yours is before them."
        return DeskAnswer((blocks + tested + charges).joinToString("\n"))
    }
}
