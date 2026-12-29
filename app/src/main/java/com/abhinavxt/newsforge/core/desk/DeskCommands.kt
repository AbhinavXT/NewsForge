package com.abhinavxt.newsforge.core.desk

import java.util.Locale

enum class DeskTopic(val label: String) {
    STOCK("One stock"), COMPANY("The company"), NEWS("News and filings"), SCANS("Scans and strategies"),
    MARKET("The market"), ALERTS("Alerts"), LISTS("Followed and muted"), TRADES("Trades and money"), APP("The app"),
}

private const val SLOW = 180_000L

/** Every command the Desk tab knows the name of, whether or not it is answered yet. */
enum class DeskCommand(
    val word: String,
    val aliases: List<String>,
    val topic: DeskTopic,
    val usage: String,
    val help: String,
    val example: String,
    val timeoutMillis: Long = 45_000,
    /** Edits the reader's data. */
    val changes: Boolean = false,
    /** The answer is not stored. */
    val private: Boolean = false,
) {
    PRICE("price", listOf("quote", "p"), DeskTopic.STOCK, "price SYM", "Price, day range, VWAP side and volume.", "price BEL"),
    LEVELS("levels", listOf("lvl"), DeskTopic.STOCK, "levels SYM", "Pivots, previous high and low and the opening range.", "levels BEL"),
    IND("ind", listOf("indicators", "ta"), DeskTopic.STOCK, "ind SYM [1m|5m|15m|30m|1h|day]", "RSI, MACD, averages, Supertrend, ADX and ATR.", "ind BEL 1h"),
    CONF("conf", listOf("confluence", "mtf"), DeskTopic.STOCK, "conf SYM", "Whether the timeframes agree.", "conf BEL"),
    CHART("chart", emptyList(), DeskTopic.STOCK, "chart SYM", "The last price and a way into the chart.", "chart BEL"),
    EXIT("exit", listOf("trail", "stop"), DeskTopic.STOCK, "exit SYM", "The trailing stop and your open trades against it.", "exit BEL"),

    VAL("val", listOf("valuation"), DeskTopic.COMPANY, "val SYM", "Fair value against the price.", "val BEL"),
    FUND("fund", listOf("fundamentals"), DeskTopic.COMPANY, "fund SYM", "The main figures from the accounts.", "fund BEL"),
    RESULTS("results", listOf("result"), DeskTopic.COMPANY, "results [SYM|latest]", "Last quarter's results and the next date.", "results BEL"),
    DIV("div", listOf("dividend", "dividends"), DeskTopic.COMPANY, "div [SYM]", "Dividends paid and due.", "div BEL"),
    PE("pe", listOf("pehistory"), DeskTopic.COMPANY, "pe SYM", "P/E now against its own past.", "pe BEL"),
    SEGMENTS("segments", listOf("business"), DeskTopic.COMPANY, "segments SYM", "Sales and profit by business.", "segments BEL"),
    HOLDERS("holders", listOf("shareholders"), DeskTopic.COMPANY, "holders SYM", "Who owns more than 1%.", "holders BEL"),
    INVESTOR("investor", listOf("investors"), DeskTopic.COMPANY, "investor [NAME]", "What a named investor holds.", "investor kacholia"),
    TARGETS("targets", listOf("target"), DeskTopic.COMPANY, "targets SYM", "Broker targets from the headlines.", "targets BEL"),
    SCORE("score", listOf("strength"), DeskTopic.COMPANY, "score SYM", "The stored buy score.", "score BEL"),

    NEWS("news", emptyList(), DeskTopic.NEWS, "news SYM", "The newest headlines on a stock.", "news BEL"),
    SEARCH("search", listOf("s"), DeskTopic.NEWS, "search TEXT", "Stories on the phone that match the text.", "search order win"),
    INSIDER("insider", listOf("insiders"), DeskTopic.NEWS, "insider [SYM]", "Insider trades and pledges.", "insider BEL"),
    DELIV("deliv", listOf("delivery"), DeskTopic.STOCK, "deliv [SYM]", "Delivered share against usual.", "deliv BEL"),
    OB("ob", emptyList(), DeskTopic.STOCK, "ob SYM", "The order block in play.", "ob BEL"),

    BOARD("board", emptyList(), DeskTopic.SCANS, "board [bull|bear]", "The F&O order-block board.", "board bull"),
    SCAN("scan", listOf("scanner"), DeskTopic.SCANS, "scan [NAME…]", "Stocks passing all the named scans.", "scan breakout", SLOW),
    QUERY("query", listOf("q", "find"), DeskTopic.SCANS, "query FORMULA", "Stocks matching a formula.", "query rsi(14) > 70", SLOW),
    SIGNALS("signals", listOf("signal", "sig"), DeskTopic.SCANS, "signals [SYM]", "Where your strategies stand.", "signals BEL"),
    COMPARE("compare", emptyList(), DeskTopic.SCANS, "compare [STRATEGY]", "A strategy against its own test.", "compare supertrend", SLOW),

    BATCH("batch", emptyList(), DeskTopic.SCANS, "batch STRATEGY [followed|held|SYM…] [SETTING=N]", "One strategy tested over many stocks.", "batch supertrend held", 600_000),
    WF("wf", listOf("walkforward"), DeskTopic.SCANS, "wf SYM STRATEGY [SETTING=N]", "How much of a tested result survives on unseen bars.", "wf BEL ema cross", SLOW),
    HEATMAP("heatmap", listOf("sweep"), DeskTopic.SCANS, "heatmap SYM STRATEGY [SETTING=N|N,N|FROM:TO:STEP]", "A result across two settings: plateau or lucky peak.", "heatmap BEL sma cross fast=10:30:5", SLOW),
    MC("mc", listOf("montecarlo"), DeskTopic.SCANS, "mc SYM STRATEGY [SETTING=N]", "The range of outcomes from reshuffled trades.", "mc BEL supertrend", SLOW),

    PREOPEN("preopen", listOf("gaps"), DeskTopic.MARKET, "preopen", "Gaps in the pre-open.", "preopen"),
    BRIEF("brief", listOf("b", "morning", "premarket"), DeskTopic.MARKET, "brief [SYM]", "The morning brief, or one stock's.", "brief BEL"),
    MARKET("market", listOf("nifty", "mood"), DeskTopic.MARKET, "market", "Indices, breadth, VIX and mood.", "market"),
    MOVERS("movers", emptyList(), DeskTopic.MARKET, "movers", "Biggest rises and falls.", "movers"),
    SECTORS("sectors", listOf("sector", "rotation"), DeskTopic.MARKET, "sectors", "How the sectors are moving.", "sectors"),
    FLOWS("flows", listOf("fii", "dii"), DeskTopic.MARKET, "flows", "FII and DII buying and selling.", "flows"),
    OPTIONS("options", listOf("oc", "pcr"), DeskTopic.MARKET, "options [NIFTY|BANKNIFTY|FINNIFTY]", "Put-call ratio, max pain and walls.", "options NIFTY"),
    CALENDAR("calendar", listOf("cal", "events"), DeskTopic.MARKET, "calendar [SYM]", "What is coming in the next two weeks.", "calendar BEL"),
    HOLIDAYS("holidays", listOf("holiday"), DeskTopic.MARKET, "holidays", "Market holidays and whether it is open.", "holidays"),
    IPO("ipo", listOf("ipos"), DeskTopic.MARKET, "ipo [NAME]", "Open and upcoming issues.", "ipo"),
    HEALTH("health", listOf("status", "up"), DeskTopic.APP, "health", "Whether the feeds, Zerodha and alerts are working.", "health"),

    ALERT("alert", emptyList(), DeskTopic.ALERTS, "alert SYM CONDITION [1m|5m|15m|30m|1h|day] [repeat]", "Set an alert on a price or an indicator.", "alert BEL > 410", changes = true),
    ALERTS("alerts", emptyList(), DeskTopic.ALERTS, "alerts [SYM]", "The alerts you have set.", "alerts"),
    UNALERT("unalert", listOf("delalert"), DeskTopic.ALERTS, "unalert ID|SYM|all", "Remove alerts.", "unalert p12", changes = true),

    FOLLOW("follow", listOf("watch"), DeskTopic.LISTS, "follow SYM", "Add a stock to your watchlist.", "follow BEL", changes = true),
    UNFOLLOW("unfollow", listOf("unwatch"), DeskTopic.LISTS, "unfollow SYM", "Take a stock off your watchlist.", "unfollow BEL", changes = true),
    WATCHLIST("watchlist", listOf("following", "wl"), DeskTopic.LISTS, "watchlist", "The stocks you follow.", "watchlist"),
    MUTE("mute", emptyList(), DeskTopic.LISTS, "mute SYM | source NAME | word TEXT", "Hide a stock, outlet or phrase.", "mute word tarot", changes = true),
    UNMUTE("unmute", emptyList(), DeskTopic.LISTS, "unmute SYM | source NAME | word TEXT", "Show it again.", "unmute BEL", changes = true),
    MUTES("mutes", listOf("muted"), DeskTopic.LISTS, "mutes", "What is muted.", "mutes"),

    SIZE("size", emptyList(), DeskTopic.TRADES, "size SYM entry= sl= [risk=]", "How many shares for your risk.", "size BEL entry=412 sl=404"),
    LOG("log", emptyList(), DeskTopic.TRADES, "log buy|sell SYM PRICE [sl=] [qty=] [tag=] [target=]", "Note a trade in the journal.", "log buy BEL 405 sl=398", changes = true),
    CLOSE("close", emptyList(), DeskTopic.TRADES, "close SYM|ID PRICE", "Close a trade in the journal.", "close BEL 419", changes = true),
    JOURNAL("journal", listOf("j", "trades"), DeskTopic.TRADES, "journal [SYM|stats|checks]", "Open trades and results.", "journal stats"),
    PAPER("paper", emptyList(), DeskTopic.TRADES, "paper [buy|sell|close|orders|stats]", "Practise with paper money.", "paper buy BEL qty=100", changes = true),
    PORTFOLIO("portfolio", listOf("pf", "holdings"), DeskTopic.TRADES, "portfolio", "Value, results and biggest holdings.", "portfolio", private = true),
    SIPS("sips", listOf("sip"), DeskTopic.TRADES, "sips", "Your SIPs at Zerodha.", "sips", private = true),
    AUTO("auto", listOf("trader"), DeskTopic.TRADES, "auto", "How the auto trader is doing.", "auto"),

    HELP("help", listOf("commands", "?"), DeskTopic.APP, "help [COMMAND|TOPIC]", "What you can ask.", "help price"),
}

sealed interface DeskLine {
    data class Run(val command: DeskCommand, val args: List<String>, val rest: String) : DeskLine {
        /** The answer is not stored. A batch over the held stocks names the holdings. */
        val private: Boolean get() = command.private || command == DeskCommand.BATCH && args.any { it.equals("held", ignoreCase = true) }
    }
    data class Unknown(val typed: String, val nearest: DeskCommand?) : DeskLine
    /** Orders, and commands that belong elsewhere. */
    data class Refused(val message: String) : DeskLine
    data object Empty : DeskLine
}

/** Western (1,234,567) or Indian (12,34,567) grouping, so that a decimal comma such as "410,5" is not read as 4105. */
private val grouped = Regex("-?(\\d{1,3}(,\\d{3})+|\\d{1,2}(,\\d{2})*,\\d{3})(\\.\\d+)?")

/** A typed figure such as "1,234.5" or "₹412"; null when it cannot be read. */
fun deskNumber(typed: String): Double? {
    val plain = typed.removePrefix("₹")
    if (',' in plain && !grouped.matches(plain)) return null
    return plain.replace(",", "").toDoubleOrNull()?.takeIf { it.isFinite() }
}

/** "BEL entry=412 sl=404" -> words [BEL], named {entry=412, sl=404}. */
data class DeskOptions(val words: List<String>, val named: Map<String, String>) {
    /** Null when [key] is absent; [DeskProblem] when it cannot be read. */
    fun number(key: String): Double? {
        val typed = named[key] ?: return null
        return deskNumber(typed) ?: throw DeskProblem("$key=$typed is not a number.")
    }
}

/** A failure to show as it is. Anything else thrown becomes a general sentence. */
class DeskProblem(message: String) : Exception(message)

object DeskCommands {
    private const val NO_ORDERS =
        "NewsForge cannot place, change or approve orders. To practise, use `paper buy`; to note a trade, use `log buy`."
    /** Under the list `help` gives. */
    const val ASK_HELP = "For a question in plain English, start with `ask`."

    /** For a line that can be taken to Ask NewsForge and is not near any command. */
    const val NOT_A_COMMAND_ASK = "That is not a command. Type `help` for the list, or ask it in Ask NewsForge."

    private val refused: Map<String, String> =
        listOf("buy", "sell", "order", "approve", "reject", "amend").associateWith { NO_ORDERS } +
            ("mf" to "Mutual funds are on the Portfolio tab.")

    private val byWord: Map<String, DeskCommand> =
        DeskCommand.entries.flatMap { c -> (c.aliases + c.word).map { it to c } }.toMap()

    private val space = Regex("\\s+")

    fun parse(line: String): DeskLine {
        val text = line.trim().removePrefix("/").trim()
        if (text.isEmpty()) return DeskLine.Empty
        val parts = text.split(space)
        val typed = parts.first()
        val word = typed.lowercase(Locale.ROOT)
        byWord[word]?.let { return DeskLine.Run(it, parts.drop(1), text.removePrefix(typed).trim()) }
        // "buy?" is still an order.
        refused[word.trim { !it.isLetterOrDigit() }]?.let { return DeskLine.Refused(it) }
        return DeskLine.Unknown(typed, nearest(word))
    }

    fun options(args: List<String>): DeskOptions {
        val (named, words) = args.partition { it.indexOf('=') > 0 }
        return DeskOptions(words, named.associate { it.substringBefore('=').lowercase(Locale.ROOT) to it.substringAfter('=') })
    }

    /** [available] are the commands that can be answered; nothing else is advertised. */
    fun help(available: Set<DeskCommand>, topic: String?): String {
        val asked = topic?.trim()?.removePrefix("/")?.lowercase(Locale.ROOT).orEmpty()
        if (asked.isEmpty()) {
            val lines = DeskTopic.entries.mapNotNull { t ->
                val words = available.filter { it.topic == t }.sorted().map { it.word }
                if (words.isEmpty()) null else "${t.label}: ${words.joinToString(", ")}"
            }
            return (lines + "Type `help price` for one command.").joinToString("\n")
        }
        val command = byWord[asked]?.let { c ->
            if (c !in available) return@let notReady(c)
            val also = if (c.aliases.isEmpty()) "" else "\nAlso: ${c.aliases.joinToString(", ")}"
            val rules = if (c in TestAnswers.COMMANDS) "\n${TestAnswers.strategies(c)}" else ""
            "${c.usage}\n${c.help}\nExample: ${c.example}$also$rules"
        }
        val named = DeskTopic.entries.firstOrNull { asked == it.name.lowercase(Locale.ROOT) || asked == it.label.lowercase(Locale.ROOT) }
        val under = named?.let { t -> available.filter { it.topic == t }.sorted().map { "${it.usage}: ${it.help}" } }.orEmpty()
        // A word that is both, such as "alerts", gets the command and then its topic.
        val found = listOfNotNull(command, under.joinToString("\n").ifEmpty { null })
        if (found.isNotEmpty()) return found.joinToString("\n\n")
        return named?.let { "Nothing under ${it.label} is ready yet." } ?: unknown(topic.orEmpty().trim(), nearest(asked))
    }

    fun notReady(command: DeskCommand): String = "`${command.word}` is not ready yet."

    fun unknown(typed: String, nearest: DeskCommand?): String {
        val meant = nearest?.let { " Did you mean `${it.word}`?" }.orEmpty()
        return "Unknown command \"$typed\".$meant Type `help` for the list."
    }

    /** At most two edits away, and less than half of what was typed; ties go to enum order. */
    private fun nearest(typed: String): DeskCommand? =
        DeskCommand.entries
            .map { c -> c to (c.aliases + c.word).minOf { distance(typed, it) } }
            .filter { (_, d) -> d <= 2 && d * 2 < typed.length }
            .minByOrNull { it.second }?.first

    private fun distance(a: String, b: String): Int {
        var above = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val row = IntArray(b.length + 1)
            row[0] = i
            for (j in 1..b.length) {
                row[j] = minOf(row[j - 1] + 1, above[j] + 1, above[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            above = row
        }
        return above[b.length]
    }
}
