package com.abhinavxt.newsforge.sourcefix

import com.abhinavxt.newsforge.core.calendar.ResultHeadlines
import com.abhinavxt.newsforge.core.dedupe.ClusterInput
import com.abhinavxt.newsforge.core.dedupe.ClusterMember
import com.abhinavxt.newsforge.core.dedupe.Clusterer
import com.abhinavxt.newsforge.core.dedupe.Headline
import com.abhinavxt.newsforge.core.dedupe.UrlCanonicalizer
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.notify.AlertCandidate
import com.abhinavxt.newsforge.core.notify.AlertSettings
import com.abhinavxt.newsforge.core.notify.NotificationPolicy
import com.abhinavxt.newsforge.core.notify.WatchTier
import com.abhinavxt.newsforge.core.research.BuyStrengthScorer
import com.abhinavxt.newsforge.core.research.Horizon
import com.abhinavxt.newsforge.core.research.Pillar
import com.abhinavxt.newsforge.core.research.PillarScore
import com.abhinavxt.newsforge.core.research.StoryFact
import com.abhinavxt.newsforge.core.research.StrengthInputs
import com.abhinavxt.newsforge.core.tag.SymbolRenames
import com.abhinavxt.newsforge.core.tag.TataMotors

/** A story after one side's intake and grouping. */
data class Tagged(val row: PoolStory, val symbols: List<String>, val category: Category, val clusterId: String, val named: List<String> = emptyList(), val noiseFor: Set<String> = emptySet())

/** Stands for the alerts that no followed stock rang. */
const val MARKET_WIDE = "market-wide"

/** The news part of one stock's score, and the stories of the week behind it. */
data class NewsPart(val score: Int?, val lines: List<String>, val stories: List<StoryFact>)

/** An alert one side rang and the other did not. */
data class AlertChange(val stock: String, val old: Tagged, val new: Tagged, val score: Double, val reason: String)

data class ScoreChange(val symbol: String, val before: NewsPart, val after: NewsPart) {
    fun total(part: NewsPart, others: Int): Int = SourceChange.total(part.score, others)

    /** Points the total moves with every other part at 50. */
    val totalMove: Int get() = total(after, 50) - total(before, 50)
    val newsMove: Int? get() = if (before.score != null && after.score != null) after.score - before.score else null
}

class SourceChange(private val rows: List<PoolStory>) {

    /** Scores are read as of the last story, plus an hour. */
    private val now = (rows.maxOfOrNull { it.publishedAt } ?: 0L) + HOUR_MS

    /** The app's intake and grouping over every story, in the order published. */
    fun intake(rules: IntakeRules, renamed: Boolean = true): List<Tagged> {
        val window = ArrayDeque<ClusterMember>()
        return rows.sortedWith(compareBy({ it.publishedAt }, { it.id })).map { row ->
            val got = rules.tag(row)
            val symbols = if (renamed) SymbolRenames.current(got.symbols) else got.symbols
            val input = ClusterInput(
                row.id,
                UrlCanonicalizer.canonicalize(row.link.ifEmpty { "https://x.test/${row.id}" }),
                Headline.tokenSet(row.title),
                symbols.toSet(),
                row.publishedAt,
            )
            while (window.isNotEmpty() && window.first().publishedAtMillis < row.publishedAt - Clusterer.DEFAULT_WINDOW_MS) {
                window.removeFirst()
            }
            val clusterId = Clusterer.assign(input, window) ?: row.id
            window.addLast(ClusterMember(clusterId, input.canonicalUrl, input.tokens, input.symbols, input.publishedAtMillis))
            Tagged(row, symbols, got.category, clusterId, SymbolRenames.current(rules.headlineSubjects(row)), rules.noise(row, got))
        }
    }

    /**
     * A sync every quarter hour, each offering what was published inside the alert age limit to the app's
     * own policy, with its quiet hours, cap per sync and once per story group. Returns each story that
     * rang and its score then.
     */
    fun replay(stories: List<Tagged>, followed: Map<String, WatchTier>, settings: AlertSettings = AlertSettings()): Map<String, Double> {
        if (stories.isEmpty()) return emptyMap()
        val rang = LinkedHashMap<String, Double>()
        val notified = HashMap<String, Long>()
        val maxAge = settings.maxAgeMinutes * MINUTE_MS
        var tick = (stories.first().row.publishedAt / TICK_MS + 1) * TICK_MS
        val last = stories.last().row.publishedAt + maxAge
        var from = 0
        var to = 0
        while (tick <= last) {
            while (to < stories.size && stories[to].row.publishedAt <= tick) to++
            while (from < to && stories[from].row.publishedAt < tick - maxAge) from++
            // A story already rung is read by then, or its group is marked: either way it cannot ring again.
            val candidates = stories.subList(from, to).filter { it.row.id !in rang }.map(::candidate)
            if (candidates.isNotEmpty()) {
                val recent = notified.filterValues { it >= tick - DEDUPE_MS }.keys
                NotificationPolicy.select(candidates, followed, recent, settings, tick, firstRun = false).forEach {
                    rang[it.candidate.id] = it.score
                    for (key in NotificationPolicy.notifiedKeys(it, tick)) notified[key] = tick
                }
            }
            tick += TICK_MS
        }
        return rang
    }

    private fun candidate(s: Tagged) = AlertCandidate(
        s.row.id, s.clusterId, s.row.title, s.row.link, s.row.sourceName,
        s.category, s.row.tier, s.row.publishedAt, s.symbols, named = s.named, noiseFor = s.noiseFor,
    )

    class Alerts(val before: Int, val after: Int, val lost: List<AlertChange>, val gained: List<AlertChange>)

    fun alerts(
        old: List<Tagged>,
        new: List<Tagged>,
        followed: Map<String, WatchTier>,
        rules: IntakeRules,
        newRules: IntakeRules,
    ): Alerts {
        val oldById = old.associateBy { it.row.id }
        val newById = new.associateBy { it.row.id }
        val oldGroups = old.groupBy({ it.clusterId }) { it.row.id }
        val newGroups = new.groupBy({ it.clusterId }) { it.row.id }
        val oldRang = replay(old, followed)
        val newRang = replay(new, followed)

        fun stocks(s: Tagged) = s.symbols.filter { it in followed }.ifEmpty { listOf(MARKET_WIDE) }
        fun group(id: String) = oldGroups.getValue(oldById.getValue(id).clusterId).toSet() +
            newGroups.getValue(newById.getValue(id).clusterId)

        /** The alerts of [mine] that [theirs] has no alert of the same story for. */
        fun only(mine: Map<String, Double>, side: Map<String, Tagged>, theirs: Map<String, Double>, other: Map<String, Tagged>, lost: Boolean) =
            mine.flatMap { (id, score) ->
                val same = group(id).filter { it in theirs }
                stocks(side.getValue(id)).filter { stock ->
                    // A market-wide alert is not lost when the story still rings, for a stock.
                    if (stock == MARKET_WIDE) same.isEmpty() else same.none { stock in other.getValue(it).symbols }
                }.map { stock ->
                    val a = oldById.getValue(id)
                    val b = newById.getValue(id)
                    AlertChange(stock, a, b, score, reason(stock, a, b, lost, rules, newRules))
                }
            }.distinctBy { it.stock to it.old.row.id }.sortedByDescending { it.score }

        fun count(rang: Map<String, Double>, side: Map<String, Tagged>) = rang.keys.sumOf { stocks(side.getValue(it)).size }

        return Alerts(
            before = count(oldRang, oldById),
            after = count(newRang, newById),
            lost = only(oldRang, oldById, newRang, newById, lost = true),
            gained = only(newRang, newById, oldRang, oldById, lost = false),
        )
    }

    private fun reason(stock: String, old: Tagged, new: Tagged, lost: Boolean, rules: IntakeRules, newRules: IntakeRules): String {
        val row = old.row
        if (stock != MARKET_WIDE && lost && stock !in new.symbols) {
            return when {
                stock !in SymbolRenames.current(rules.named(row.title)) -> "summary only"
                stock !in newRules.named(row.title) -> "word or namesake, not this company"
                else -> "named as broker, lender or host"
            }
        }
        if (stock != MARKET_WIDE && !lost && stock !in old.symbols) return "stock newly found"
        if (stock == MARKET_WIDE && old.category == new.category && old.symbols.isNotEmpty() && new.symbols.isEmpty() && lost) {
            return "no stock on it now, so it scores lower"
        }
        if (lost && stock in new.noiseFor) return "known noise"
        if (old.category != new.category) {
            return if (lost && rules is OldRules) "kind, old one from ${rules.kindSource(row, old.category)}" else "new kind"
        }
        return if (lost) "per-sync cap or story group" else "room under the cap, or story group"
    }

    /** Stories as a stock's page reads them: one row per group, under every stock any member carries. */
    fun facts(stories: List<Tagged>): Map<String, List<StoryFact>> {
        val byStock = HashMap<String, MutableList<StoryFact>>()
        for ((clusterId, members) in stories.groupBy { it.clusterId }) {
            val anchor = members.firstOrNull { it.row.id == clusterId } ?: members.first()
            val fact = StoryFact(
                anchor.row.publishedAt,
                anchor.row.title,
                ResultHeadlines.category(anchor.category, anchor.row.title, anchor.row.summary),
                members.map { it.row.sourceName }.distinct().size,
            )
            members.flatMap { it.symbols }.distinct().forEach { byStock.getOrPut(it) { ArrayList() }.add(fact) }
        }
        return byStock
    }

    fun newsPart(symbol: String, facts: List<StoryFact>): NewsPart {
        val recent = facts.sortedByDescending { it.publishedAt }.take(MAX_STORIES)
        val part = BuyStrengthScorer.score(StrengthInputs(symbol, now, stories = recent), weights = null).pillar(Pillar.NEWS)!!
        return NewsPart(
            part.score,
            part.factors.map { "${it.label}: ${it.note}" },
            recent.filter { now - it.publishedAt in 0..WEEK_MS },
        )
    }

    /** Every stock whose week of stories differs between the two sides. */
    fun scores(old: List<Tagged>, new: List<Tagged>, only: Set<String>? = null): List<ScoreChange> {
        val before = facts(old)
        val after = facts(new)
        return (before.keys + after.keys).filter { only == null || it in only }.sorted().map {
            ScoreChange(it, newsPart(it, before[it].orEmpty()), newsPart(it, after[it].orEmpty()))
        }
    }

    /** The most written-about stocks under the new tags, renamed ones apart. */
    fun busiest(new: List<Tagged>, count: Int = 30): List<String> = facts(new)
        .filterKeys { it !in RENAMED }
        .entries.sortedWith(compareByDescending<Map.Entry<String, List<StoryFact>>> { it.value.size }.thenBy { it.key })
        .take(count).map { it.key }

    companion object {
        /** The symbols NSE's renames and the Tata Motors split brought in. */
        val RENAMED: List<String> = (SymbolRenames.OLD_TO_NEW.values + TataMotors.COMMERCIAL).distinct()

        /** The score the app would give with the News part at [news] and every other part at [others]. */
        fun total(news: Int?, others: Int): Int {
            val parts = Pillar.entries.map {
                if (it == Pillar.NEWS) {
                    PillarScore(it, news, emptyList(), if (news == null) 0.0 else 1.0)
                } else {
                    PillarScore(it, others, emptyList(), 1.0)
                }
            }
            return BuyStrengthScorer.tally(parts, emptyList(), Horizon.SWING, null).score
        }

        private const val MINUTE_MS = 60_000L
        private const val TICK_MS = 15 * MINUTE_MS
        private const val HOUR_MS = 60 * MINUTE_MS
        private const val DEDUPE_MS = 48 * HOUR_MS
        private const val WEEK_MS = 7 * 24 * HOUR_MS
        private const val MAX_STORIES = 80
    }
}
