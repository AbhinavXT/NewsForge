package com.abhinavxt.newsforge.core.auto

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.Watched
import kotlin.math.abs

/** The stocks the trader may buy. Names are stored; do not rename. */
enum class StockList(val label: String, val index: String?) {
    NIFTY_50("Nifty 50", "NIFTY 50"), NEXT_50("Next 50", "NIFTY NEXT 50"), FOLLOWED("Followed", null), HELD("Held", null)
}

data class AutoSettings(
    val money: Double = PaperBook.DEFAULT_CASH,
    val list: StockList = StockList.NIFTY_50,
    val maxOpen: Int = 8,
    val riskPercent: Double = 1.0,
    val pauseFall: Double = 15.0,
    /** Whether the best strategy that failed its test may still be traded, marked as a trial. */
    val trial: Boolean = true,
) {
    fun problem(): String? = when {
        !money.isFinite() || money < 10_000 -> "Maximum money must be at least ₹10,000"
        maxOpen !in 1..50 -> "Most trades at once must be 1 to 50"
        !(riskPercent > 0 && riskPercent <= 10) -> "The most to lose on one trade must be above 0 and at most 10%"
        !(pauseFall >= 1 && pauseFall <= 100) -> "The fall that stops buying must be 1 to 100%"
        else -> null
    }
}

/** One strategy's result on sessions its settings were not chosen on. */
data class Tested(
    val totalPercent: Double, val indexPercent: Double, val worstFall: Double,
    val trades: Int, val averagePercent: Double, val spreadPercent: Double, val luckPercent: Double,
)

/** A strategy and its test; [failed] says why it did not pass, or is null when it did. */
data class Judged(val rule: Watched, val tested: Tested?, val failed: String?) {
    /** A pick that did not pass is traded only as a trial. */
    val trial: Boolean get() = failed != null
}

data class LearnReport(val learnedThrough: Long, val from: Long, val verdicts: List<Judged>, val runs: Int)

/** The pot at one close: its value net of the charges set aside, and the part of it in shares. */
data class DayValue(val day: Long, val value: Double, val invested: Double, val index: Double?)

enum class Pause { READER, FALL }

/**
 * A learning under way. It reads bars up to [through] only, however long it takes; [id] is when it
 * began, so work done for an earlier one is never applied.
 */
data class LearnJob(
    val id: Long, val through: Long, val symbols: List<String>,
    /** Given up, because most of the list had no history; the reader has to ask again. */
    val stopped: Boolean = false,
)

/** Stocks whose prices were asked for while the latest finished session was [day], and those that did not answer. */
data class Asked(
    val day: Long, val symbols: Set<String> = emptySet(), val unanswered: Set<String> = emptySet(),
    /** Rounds in a row that brought nothing, and when the next may be tried. */
    val failures: Int = 0, val nextAt: Long = 0,
)

data class AutoState(
    val settings: AutoSettings,
    val symbols: List<String>,
    val report: LearnReport?,
    val picks: List<Judged>,
    val trades: List<PaperTrade>,
    /** What the closed trades made after charges, kept so they are not costed again every session. */
    val realised: Double,
    /** The last session (epoch day) worked through; 0 before the first. */
    val lastSession: Long,
    val days: List<DayValue>,
    /** The highest value since the start or the last resume. */
    val high: Double,
    val pause: Pause?,
    /** Strategies the live record dropped, and the session it happened in. */
    val dropped: Map<Strategy, Long>,
    /** Each held or ordered stock's latest processed bars (session and close), oldest first. */
    val closes: Map<String, List<Pair<Long, Double>>>,
    val log: List<Pair<Long, String>>,
    val job: LearnJob? = null,
    val asked: Asked? = null,
    /** Small bonuses NSE told of, by stock: (session, shares per old share). */
    val factors: Map<String, List<Pair<Long, Double>>> = emptyMap(),
    /** Stocks whose stored bars were downloaded since only final ones are kept; no others are read. */
    val verified: Set<String> = emptySet(),
    /** Beside a factor, by stock and the factor's session: an earlier session and its close as traded. */
    val traded: Map<String, Map<Long, Pair<Long, Double>>> = emptyMap(),
) {
    /** This state with [next] as its trades, and whatever closed on the way added to [realised]. */
    fun withTrades(next: List<PaperTrade>): AutoState {
        val open = trades.filter { it.open }.mapTo(HashSet()) { it.id }
        return copy(trades = next, realised = realised + next.filter { !it.open && it.id in open }.sumOf { it.realised ?: 0.0 })
    }

    /** One line per record; unknown lines are ignored on reading, and the last line proves it is whole. */
    fun encode(): String = buildString {
        fun line(key: String, vararg values: Any?) {
            append(key).append('=').append(values.joinToString("|") { clean(it?.toString().orEmpty()) }).append('\n')
        }
        fun judged(key: String, j: Judged) {
            val t = j.tested
            line(
                key, j.rule.key, j.failed?.let { "!$it" },
                t?.totalPercent, t?.indexPercent, t?.worstFall, t?.trades, t?.averagePercent, t?.spreadPercent, t?.luckPercent,
            )
        }
        line("auto", 1)
        line("money", settings.money)
        line("list", settings.list.name)
        line("maxOpen", settings.maxOpen)
        line("risk", settings.riskPercent)
        line("pauseFall", settings.pauseFall)
        line("trial", settings.trial)
        line("symbols", *symbols.toTypedArray())
        report?.let { r ->
            line("report", r.learnedThrough, r.from, r.runs)
            r.verdicts.forEach { judged("verdict", it) }
        }
        picks.forEach { judged("pick", it) }
        line("last", lastSession)
        line("high", high)
        line("pause", pause?.name)
        dropped.entries.sortedBy { it.key.name }.forEach { line("drop", it.key.name, it.value) }
        closes.entries.sortedBy { it.key }.forEach { c -> line("close", c.key, *c.value.flatMap { listOf(it.first, it.second) }.toTypedArray()) }
        job?.let { line("job", it.id, it.through, *it.symbols.toTypedArray()) }
        if (job?.stopped == true) line("stopped", 1)
        asked?.let {
            line("asked", it.day, *it.symbols.sorted().toTypedArray())
            line("unanswered", *it.unanswered.sorted().toTypedArray())
            line("wait", it.failures, it.nextAt)
        }
        factors.entries.sortedBy { it.key }.forEach { f -> line("factor", f.key, *f.value.flatMap { listOf(it.first, it.second) }.toTypedArray()) }
        traded.entries.sortedBy { it.key }.forEach { t ->
            line("traded", t.key, *t.value.entries.sortedBy { it.key }.flatMap { listOf<Any>(it.key, it.value.first, it.value.second) }.toTypedArray())
        }
        line("verified", *verified.sorted().toTypedArray())
        line("realised", realised)
        line("trades", trades.size)
        days.forEach { line("day", it.day, it.value, it.invested, it.index) }
        log.forEach { line("log", it.first, it.second) }
        // The paper book writes the trades; its cash line is replaced by "money" above.
        PaperBook.encode(settings.money, trades).lineSequence().drop(1).filter { it.isNotEmpty() }.forEach { append("trade=").append(it).append('\n') }
        append(END)
    }

    companion object {
        private const val END = "end"

        fun start(settings: AutoSettings, symbols: List<String>, after: Long = 0) = AutoState(
            settings, symbols, null, emptyList(), emptyList(), 0.0, after, emptyList(), settings.money, null, emptyMap(), emptyMap(), emptyList(),
        )

        private fun clean(s: String) = s.replace('|', '/').replace('\n', ' ')

        private fun finite(s: String): Double = s.toDouble().also { require(it.isFinite()) }

        /**
         * A trade exactly as the paper book would write it again, extra fields aside. The book reads a
         * damaged number as absent, which here would reopen a closed trade or lose its stop.
         */
        private fun trade(money: Double, line: String): PaperTrade {
            val t = PaperBook.decode(line).second.single()
            val written = PaperBook.encode(money, listOf(t)).lines()[1].split('|')
            require(line.split('|').mapIndexed { i, field -> if (i == 1) SymbolRenames.current(field) else field }.take(written.size) == written)
            require(t.quantity > 0 && listOfNotNull(t.entry, t.exit, t.stop, t.firstStop).all { it.isFinite() && it > 0 })
            val closed = t.exit != null
            require(closed == (t.closedAtMillis != null) && closed == (t.exitReason != null) && !(closed && t.pending))
            return t
        }

        /** Null for text that is damaged or cut short, so it is never taken for a fresh start. */
        fun decode(raw: String?): AutoState? = runCatching {
            val lines = raw!!.lines()
            require(lines.first() == "auto=1" && lines.last() == END)
            val records = lines.filter { '=' in it }.map { it.substringBefore('=') to it.substringAfter('=') }
            fun all(key: String) = records.filter { it.first == key }.map { it.second.split('|') }
            fun one(key: String) = records.first { it.first == key }.second
            fun <V> bySymbol(key: String, read: (List<String>) -> Pair<String, V>): Map<String, V> =
                SymbolRenames.current(all(key).associate(read))

            /** Null for a strategy this version does not know, which it therefore must not trade. */
            fun judged(p: List<String>): Judged? {
                val rule = Watched.decode(p[0]).firstOrNull() ?: return null
                val tested = if (p[2].isEmpty()) null else Tested(
                    p[2].toDouble(), p[3].toDouble(), p[4].toDouble(), p[5].toInt(), p[6].toDouble(), p[7].toDouble(), p[8].toDouble(),
                )
                return Judged(rule, tested, p[1].takeIf { it.isNotEmpty() }?.removePrefix("!"))
            }

            val money = one("money").toDouble()
            val settings = AutoSettings(
                money = money,
                list = StockList.entries.firstOrNull { it.name == one("list") } ?: StockList.NIFTY_50,
                maxOpen = one("maxOpen").toInt(),
                riskPercent = one("risk").toDouble(),
                pauseFall = one("pauseFall").toDouble(),
                trial = one("trial").toBooleanStrict(),
            )
            require(settings.problem() == null)
            val trades = records.filter { it.first == "trade" }.map { trade(money, it.second) }
            require(trades.size == one("trades").toInt())
            val realised = finite(one("realised"))
            require(abs(realised - trades.filter { !it.open }.sumOf { it.realised ?: 0.0 }) < 0.01)
            AutoState(
                settings = settings,
                symbols = SymbolRenames.current(one("symbols").split('|').filter { it.isNotEmpty() }),
                report = all("report").firstOrNull()?.let { r ->
                    LearnReport(r[0].toLong(), r[1].toLong(), all("verdict").mapNotNull(::judged), r[2].toInt())
                },
                picks = all("pick").mapNotNull(::judged),
                trades = trades,
                realised = realised,
                lastSession = one("last").toLong(),
                days = all("day").map { DayValue(it[0].toLong(), finite(it[1]), finite(it[2]), it[3].takeIf(String::isNotEmpty)?.let(::finite)) },
                high = finite(one("high")),
                // A pause this version cannot name is still a pause.
                pause = one("pause").takeIf { it.isNotEmpty() }?.let { name -> Pause.entries.firstOrNull { it.name == name } ?: Pause.READER },
                dropped = all("drop").mapNotNull { d -> Strategy.entries.firstOrNull { it.name == d[0] }?.let { it to d[1].toLong() } }.toMap(),
                closes = bySymbol("close") { c ->
                    require(c.size >= 3 && c.size % 2 == 1)
                    c[0] to c.drop(1).chunked(2) { it[0].toLong() to finite(it[1]).also { close -> require(close > 0) } }
                },
                log = all("log").map { it[0].toLong() to it[1] },
                job = all("job").firstOrNull()?.let { j -> LearnJob(j[0].toLong(), j[1].toLong(), SymbolRenames.current(j.drop(2).filter { it.isNotEmpty() }), stopped = records.any { it.first == "stopped" }) },
                asked = all("asked").firstOrNull()?.let { a ->
                    val wait = all("wait").firstOrNull()
                    Asked(
                        a[0].toLong(), SymbolRenames.current(a.drop(1).filter { it.isNotEmpty() }).toSet(), SymbolRenames.current(all("unanswered").firstOrNull().orEmpty().filter { it.isNotEmpty() }).toSet(),
                        wait?.get(0)?.toInt() ?: 0, wait?.get(1)?.toLong() ?: 0,
                    )
                },
                verified = SymbolRenames.current(all("verified").firstOrNull().orEmpty().filter { it.isNotEmpty() }).toSet(),
                factors = bySymbol("factor") { f -> f[0] to f.drop(1).chunked(2) { it[0].toLong() to finite(it[1]).also { n -> require(n > 0) } } },
                traded = bySymbol("traded") { t ->
                    require(t.size % 3 == 1)
                    t[0] to t.drop(1).chunked(3).associate { it[0].toLong() to (it[1].toLong() to finite(it[2]).also { close -> require(close > 0) }) }
                },
            )
        }.getOrNull()
    }
}
