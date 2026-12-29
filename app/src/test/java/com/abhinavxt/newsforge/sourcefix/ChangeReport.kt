package com.abhinavxt.newsforge.sourcefix

import com.abhinavxt.newsforge.core.notify.WatchTier
import com.abhinavxt.newsforge.core.tag.SymbolRenames
import java.util.Locale
import kotlin.math.abs

/**
 * The before and after, written for the user. [marks] says which lost alerts a person judged `real` or
 * `noise`, keyed by story id and stock.
 */
class ChangeReport(
    rows: List<PoolStory>,
    private val before: IntakeRules,
    private val after: IntakeRules,
    followed: Map<String, WatchTier>?,
    private val marks: Map<Pair<String, String>, String> = emptyMap(),
) {
    private val change = SourceChange(rows)
    private val rowCount = rows.size
    val old = change.intake(before)
    val new = change.intake(after)
    val stocks: List<String> = followed?.keys?.toList() ?: change.busiest(new)

    /** Each way of following the stocks, by the name it is reported under. */
    val alerts: Map<String, SourceChange.Alerts> = (
        if (followed != null) {
            mapOf("As followed" to followed)
        } else {
            mapOf(
                "Watching" to stocks.associateWith { WatchTier.WATCHING },
                "Holding" to stocks.associateWith { WatchTier.HOLDING },
            )
        }
        ).mapValues { change.alerts(old, new, it.value, before, after) }

    /** The renamed symbols are told apart, so they are left out of the other figures' lists. */
    val scores: List<ScoreChange> = change.scores(old, new).filter { it.symbol !in SourceChange.RENAMED }

    private val detailed = alerts.values.last()
    private val label = alerts.keys.last()

    private fun mark(a: AlertChange): String? = marks[a.old.row.id to a.stock]

    private fun line(a: AlertChange): String {
        val kind = if (a.old.category == a.new.category) a.old.category.label else "${a.old.category.label} → ${a.new.category.label}"
        val stock = if (a.old.symbols == a.new.symbols) "" else " · stocks ${show(a.old.symbols)} → ${show(a.new.symbols)}"
        val judged = mark(a)?.let { " · judged $it" }.orEmpty()
        return "- **${a.stock}** ${a.old.row.title} (${a.old.row.sourceName}) · $kind$stock · ${a.reason}$judged"
    }

    private fun show(symbols: List<String>) = symbols.joinToString("+").ifEmpty { "none" }

    private fun part(score: Int?) = score?.toString() ?: "none"

    private fun moves() = scores.filter { it.before.score != it.after.score }

    private fun largest() = moves().sortedWith(
        compareByDescending<ScoreChange> { abs(it.totalMove) }.thenByDescending { abs(it.newsMove ?: 0) }.thenBy { it.symbol },
    )

    private fun totals(): List<String> {
        val news = moves()
        val rows = alerts.map { (name, a) ->
            fun split(list: List<AlertChange>) = "${list.count { it.stock != MARKET_WIDE }} + ${list.count { it.stock == MARKET_WIDE }}"
            "| $name | ${a.before} | ${a.after} | ${split(a.lost)} | ${split(a.gained)} |"
        }
        return listOf(
            "| Followed at | Alerts before | After | Lost (your stocks + market-wide) | Gained |",
            "| --- | --- | --- | --- | --- |",
        ) + rows + listOf(
            "",
            "News part of the score: ${scores.size} stocks have stories, ${news.size} change; " +
                "${news.count { abs(it.newsMove ?: 0) >= 10 }} by 10 or more, ${news.count { abs(it.newsMove ?: 0) >= 20 }} by 20 or more, " +
                "largest ${news.maxOfOrNull { abs(it.newsMove ?: 0) } ?: 0}; ${news.count { it.after.score == null }} lose it, " +
                "${news.count { it.before.score == null }} gain one. Total score (other parts at 50): largest move " +
                "${news.maxOfOrNull { abs(it.totalMove) } ?: 0}, ${news.count { abs(it.totalMove) > 1 }} move by more than 1.",
        )
    }

    /** Lost alerts judged real or noise, for the top of both files. */
    private fun judged(): String {
        val real = detailed.lost.count { mark(it) == "real" }
        val noise = detailed.lost.count { mark(it) == "noise" }
        return "Lost alerts at $label judged by reading them: **$real real news of that stock, $noise noise**, " +
            "${detailed.lost.size - real - noise} not judged."
    }

    private fun renamed(): List<String> {
        val raw = change.intake(before, renamed = false)
        val followed = SourceChange.RENAMED.associateWith { WatchTier.HOLDING }
        val rangBefore = change.replay(raw, followed)
        val rangAfter = change.replay(new, followed)
        val rawFacts = change.facts(raw)
        val newFacts = change.facts(new)
        val rawById = raw.associateBy { it.row.id }
        val newById = new.associateBy { it.row.id }
        return listOf(
            "| Symbol | Stories before, under it | Under the old symbol | After | Holding alerts before → after | News part before → after |",
            "| --- | --- | --- | --- | --- | --- |",
        ) + SourceChange.RENAMED.map { symbol ->
            val was = SymbolRenames.OLD_TO_NEW.entries.firstOrNull { it.value == symbol }?.key
            val oldName = was?.let { o -> "${raw.count { o in it.symbols }} ($o)" } ?: "-"
            "| $symbol | ${raw.count { symbol in it.symbols }} | $oldName | ${new.count { symbol in it.symbols }} " +
                "| ${rangBefore.keys.count { symbol in rawById.getValue(it).symbols }} → ${rangAfter.keys.count { symbol in newById.getValue(it).symbols }} " +
                "| ${part(change.newsPart(symbol, rawFacts[symbol].orEmpty()).score)} → ${part(change.newsPart(symbol, newFacts[symbol].orEmpty()).score)} |"
        }
    }

    private fun scoreLine(s: ScoreChange) =
        "- **${s.symbol}** News ${part(s.before.score)} → ${part(s.after.score)}; total ${s.total(s.before, 50)} → ${s.total(s.after, 50)} " +
            "(others at 30: ${s.total(s.before, 30)} → ${s.total(s.after, 30)}; at 70: ${s.total(s.before, 70)} → ${s.total(s.after, 70)})"

    private fun <T> spread(list: List<T>, count: Int): List<T> =
        if (list.size <= count) list else List(count) { list[it * list.size / count] }

    fun summary(): String {
        val lost = detailed.lost
        val worst = lost.sortedWith(compareBy<AlertChange> { mark(it) != "real" }.thenBy { it.stock == MARKET_WIDE }.thenBy { mark(it) == "noise" }.thenByDescending { it.score }).take(10)
        val noise = spread(lost.filter { mark(it) == "noise" }.ifEmpty { lost - worst.toSet() }, 10)
        return (
            listOf("# What the new sorting rules change", "", "$rowCount stored stories; ${stocks.size} stocks: ${stocks.joinToString(", ")}.", judged(), "") +
                totals() +
                listOf("", "## 10 worst losses ($label)") + worst.map(::line) +
                listOf("", "## 10 typical removals ($label)") + noise.map(::line) +
                listOf("", "## 10 gains ($label)") + spread(detailed.gained, 10).map(::line) +
                listOf("", "## 10 largest score moves") + largest().take(10).map(::scoreLine) +
                listOf("", "## Renamed symbols") + renamed() +
                listOf(
                    "",
                    "## What this cannot show",
                    "Your own alerts and scores (no watchlist, holdings or other score parts here); the \"News and price\" line " +
                        "(no prices), so real moves can differ; learned weights and mutes; the morning digest; summaries past 600 " +
                        "characters; stories no feed carried; other weeks. A sync is taken every 15 minutes.",
                    "",
                    "**Merge, change, or stop?**",
                )
            ).joinToString("\n", postfix = "\n")
    }

    fun full(): String {
        val out = ArrayList<String>()
        out += "$rowCount stories. Followed: ${stocks.joinToString(",")}"
        out += judged()
        out += ""
        out += totals()
        for ((name, a) in alerts) {
            for ((title, list) in listOf("Lost" to a.lost, "Gained" to a.gained)) {
                out += ""
                out += "## $title, $name (${list.size}), by stock"
                list.groupBy { it.stock }.toSortedMap().forEach { (stock, changes) ->
                    out += ""
                    out += "### $stock (${changes.size})"
                    changes.forEach { out += "${line(it)} [${it.old.row.id}]" }
                }
            }
        }
        out += ""
        out += "## Buy strength, followed stocks and every stock that moves"
        for (s in scores.filter { it.symbol in stocks } + largest().filter { it.symbol !in stocks }) {
            out += ""
            out += scoreLine(s).removePrefix("- ")
            out += "  before: " + s.before.lines.joinToString(" | ")
            out += "  after:  " + s.after.lines.joinToString(" | ")
            val was = s.before.stories.associateBy { it.title }
            val now = s.after.stories.associateBy { it.title }
            (was - now.keys).values.forEach { out += "  dropped [${it.category.label}] ${it.title}" }
            (now - was.keys).values.forEach { out += "  added [${it.category.label}] ${it.title}" }
            was.values.forEach { a ->
                val b = now[a.title] ?: return@forEach
                if (a.category != b.category) out += String.format(Locale.US, "  kind %s → %s: %s", a.category.label, b.category.label, a.title)
            }
        }
        out += ""
        out += "## Renamed symbols"
        out += renamed()
        return out.joinToString("\n", postfix = "\n")
    }
}
