package com.abhinavxt.newsforge.core.auto

import com.abhinavxt.newsforge.core.plan.PaperBook
import com.abhinavxt.newsforge.core.plan.PaperTrade
import com.abhinavxt.newsforge.core.strategy.Strategy
import com.abhinavxt.newsforge.core.strategy.Watched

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

data class AutoState(
    val settings: AutoSettings,
    val symbols: List<String>,
    val report: LearnReport?,
    val picks: List<Judged>,
    val trades: List<PaperTrade>,
    /** The last session (epoch day) worked through; 0 before the first. */
    val lastSession: Long,
    val days: List<DayValue>,
    /** The highest value since the start or the last resume. */
    val high: Double,
    val pause: Pause?,
    /** Strategies the live record dropped, and the session it happened in. */
    val dropped: Map<Strategy, Long>,
    /** Each held or ordered stock's last processed bar: its session and close. */
    val closes: Map<String, Pair<Long, Double>>,
    val log: List<Pair<Long, String>>,
) {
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
        closes.entries.sortedBy { it.key }.forEach { line("close", it.key, it.value.first, it.value.second) }
        days.forEach { line("day", it.day, it.value, it.invested, it.index) }
        log.forEach { line("log", it.first, it.second) }
        // The paper book writes the trades; its cash line is replaced by "money" above.
        PaperBook.encode(settings.money, trades).lineSequence().drop(1).filter { it.isNotEmpty() }.forEach { append("trade=").append(it).append('\n') }
        append(END)
    }

    companion object {
        private const val END = "end"

        fun start(settings: AutoSettings, symbols: List<String>, after: Long = 0) = AutoState(
            settings, symbols, null, emptyList(), emptyList(), after, emptyList(), settings.money, null, emptyMap(), emptyMap(), emptyList(),
        )

        private fun clean(s: String) = s.replace('|', '/').replace('\n', ' ')

        /** Null for text that is damaged or cut short, so it is never taken for a fresh start. */
        fun decode(raw: String?): AutoState? = runCatching {
            val lines = raw!!.lines()
            require(lines.first() == "auto=1" && lines.last() == END)
            val records = lines.filter { '=' in it }.map { it.substringBefore('=') to it.substringAfter('=') }
            fun all(key: String) = records.filter { it.first == key }.map { it.second.split('|') }
            fun one(key: String) = records.first { it.first == key }.second

            /** Null for a strategy this version does not know, which it therefore must not trade. */
            fun judged(p: List<String>): Judged? {
                val rule = Watched.decode(p[0]).firstOrNull() ?: return null
                val tested = if (p[2].isEmpty()) null else Tested(
                    p[2].toDouble(), p[3].toDouble(), p[4].toDouble(), p[5].toInt(), p[6].toDouble(), p[7].toDouble(), p[8].toDouble(),
                )
                return Judged(rule, tested, p[1].takeIf { it.isNotEmpty() }?.removePrefix("!"))
            }

            val money = one("money").toDouble()
            require(money > 0 && money.isFinite())
            val settings = AutoSettings(
                money = money,
                list = StockList.entries.firstOrNull { it.name == one("list") } ?: StockList.NIFTY_50,
                maxOpen = one("maxOpen").toInt(),
                riskPercent = one("risk").toDouble(),
                pauseFall = one("pauseFall").toDouble(),
                trial = one("trial").toBooleanStrict(),
            )
            val tradeLines = records.filter { it.first == "trade" }.map { it.second }
            val trades = PaperBook.decode(tradeLines.joinToString("\n")).second
            require(trades.size == tradeLines.size)
            AutoState(
                settings = settings,
                symbols = one("symbols").split('|').filter { it.isNotEmpty() },
                report = all("report").firstOrNull()?.let { r ->
                    LearnReport(r[0].toLong(), r[1].toLong(), all("verdict").mapNotNull(::judged), r[2].toInt())
                },
                picks = all("pick").mapNotNull(::judged),
                trades = trades,
                lastSession = one("last").toLong(),
                days = all("day").map { DayValue(it[0].toLong(), it[1].toDouble(), it[2].toDouble(), it[3].takeIf(String::isNotEmpty)?.toDouble()) },
                high = one("high").toDouble(),
                // A pause this version cannot name is still a pause.
                pause = one("pause").takeIf { it.isNotEmpty() }?.let { name -> Pause.entries.firstOrNull { it.name == name } ?: Pause.READER },
                dropped = all("drop").mapNotNull { d -> Strategy.entries.firstOrNull { it.name == d[0] }?.let { it to d[1].toLong() } }.toMap(),
                closes = all("close").associate { it[0] to (it[1].toLong() to it[2].toDouble()) },
                log = all("log").map { it[0].toLong() to it[1] },
            )
        }.getOrNull()
    }
}
