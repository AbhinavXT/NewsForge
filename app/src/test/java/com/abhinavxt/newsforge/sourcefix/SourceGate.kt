package com.abhinavxt.newsforge.sourcefix

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.notify.AlertCandidate
import com.abhinavxt.newsforge.core.notify.AlertSettings
import com.abhinavxt.newsforge.core.notify.NotificationPolicy
import com.abhinavxt.newsforge.core.notify.WatchTier
import com.abhinavxt.newsforge.core.tag.SymbolRenames
import com.abhinavxt.newsforge.core.tag.TataMotors
import java.time.LocalTime
import java.util.Locale

/** A hand-labelled story joined with its row of the pool. Codes: S, M, C or U; a tag with none is W. */
data class Labelled(
    val story: PoolStory,
    val stocks: Map<String, Char>,
    /** Fair kinds, best first; empty when the labeller could not tell. */
    val kinds: List<Category>,
    val wanted: Boolean,
) {
    companion object {
        /** `set-a-labels.tsv`: a header, then id, feedKind, title, summary, stocks, kinds, holder_would_want, note. */
        fun parse(labels: List<String>, pool: Map<String, PoolStory>): List<Labelled> = labels.withIndex().drop(1).filter { it.value.isNotBlank() }.map { (at, line) ->
            val c = line.split("\t")
            // By its line, not its id: a set that is still unread may be the one at fault.
            val row = requireNotNull(pool[c[0]]) { "The story on line ${at + 1} is not in the pool" }
            Labelled(
                story = row.copy(feedKind = FeedKind.valueOf(c[1].trim()), title = c[2], summary = c[3].takeIf { it.isNotBlank() && it != "-" }),
                stocks = c[4].split(",").map { it.trim() }.filter { it.isNotEmpty() && it != "-" }.associate {
                    SymbolRenames.current(it.substringBefore('=').trim()) to it.substringAfter('=').trim().single()
                },
                kinds = c[5].split(",").map { it.trim() }.filter { it.isNotEmpty() && it != "-" && it != "?" }.map(Category::valueOf),
                wanted = c[6].trim().equals("yes", ignoreCase = true),
            )
        }
    }
}

/** One row of the acceptance table. */
data class Limit(val name: String, val old: String, val new: String, val pass: Boolean)

/** A figure reported beside the limits, with none of its own. */
data class Figure(val name: String, val old: String, val new: String)

class GateResult(val limits: List<Limit>, val figures: List<Figure>, val failing: Map<String, List<String>>, val found: List<String>) {
    /** With [totalsOnly], counts alone: no headline, story id or stock, so that the set stays unread. */
    fun text(stories: Int, totalsOnly: Boolean = false): String {
        val out = ArrayList<String>()
        out += "$stories stories"
        out += "| Limit | Old rules | New rules | |"
        out += "| --- | --- | --- | --- |"
        limits.forEach { out += "| ${it.name} | ${it.old} | ${it.new} | ${if (it.pass) "PASS" else "FAIL"} |" }
        figures.forEach { out += "| ${it.name} (no limit) | ${it.old} | ${it.new} | |" }
        out += "True subjects newly found (no limit): ${found.size}"
        if (totalsOnly) return out.joinToString("\n", postfix = "\n")
        (failing + ("newly found" to found)).forEach { (name, list) ->
            out += ""
            out += "## $name (${list.size})"
            out += list
        }
        return out.joinToString("\n", postfix = "\n")
    }
}

/** The one-time check of section 6 of the design, on stories the rules were not made from. */
object SourceGate {

    private class Side(val stories: List<Intake>)

    /** [part] of [of], as "3 of 40 (7.5%)". */
    private data class Rate(val part: Int, val of: Int) {
        val percent: Double get() = if (of == 0) 0.0 else 100.0 * part / of
        override fun toString() = String.format(Locale.US, "%d of %d (%.1f%%)", part, of, percent)
    }

    fun run(stories: List<Labelled>, before: IntakeRules, after: IntakeRules): GateResult {
        val failing = LinkedHashMap<String, MutableList<String>>()
        val found = ArrayList<String>()
        fun fail(name: String, s: Labelled, detail: String) =
            failing.getOrPut(name) { ArrayList() }.add("${s.story.id} $detail: ${s.story.title}")

        val old = Side(stories.map { s -> before.tag(s.story).let { it.copy(symbols = mapped(it.symbols, s)) } })
        val new = Side(stories.map { after.tag(it.story) })

        fun notSubjects(side: Side, record: Boolean): Rate {
            var bad = 0
            var all = 0
            stories.zip(side.stories).forEach { (s, got) ->
                for (symbol in got.symbols) {
                    val code = s.stocks[symbol] ?: 'W'
                    if (code == 'U') continue
                    all++
                    if (code != 'M' && code != 'W') continue
                    bad++
                    if (record) fail("tags that are not subjects", s, "$symbol=$code")
                }
            }
            return Rate(bad, all)
        }
        val oldBad = notSubjects(old, record = false)
        val newBad = notSubjects(new, record = true)

        var had = 0
        var lost = 0
        var lostNamed = 0
        var kindJudged = 0
        var oldNotBorne = 0
        var newNotBorne = 0
        var oldWrong = 0
        var newWrong = 0
        var rightSpecific = 0
        var toGeneral = 0
        val holding = Rung()
        val watching = Rung()
        val rang = intArrayOf(0, 0)
        val silenced = intArrayOf(0, 0)
        var marketRang = 0
        var marketLost = 0
        for (i in stories.indices) {
            val s = stories[i]
            val a = old.stories[i]
            val b = new.stories[i]
            val subjects = s.stocks.filterValues { it == 'S' || it == 'C' }.keys
            val named = SymbolRenames.current(before.named(s.story.title)) + after.named(s.story.title)
            for (symbol in subjects) {
                if (symbol !in a.symbols) {
                    if (symbol in b.symbols) found += "${s.story.id} $symbol: ${s.story.title}"
                    continue
                }
                had++
                if (symbol in b.symbols) continue
                lost++
                val inHeadline = symbol in named
                if (inHeadline) lostNamed++
                fail("true subjects lost", s, symbol + if (inHeadline) " (named in the headline)" else "")
            }
            if (s.kinds.isNotEmpty()) {
                kindJudged++
                if (a.category !in s.kinds) {
                    oldNotBorne++
                    if (a.category != Category.OTHER) oldWrong++
                }
                if (b.category !in s.kinds) {
                    newNotBorne++
                    fail("kinds not borne out", s, "${b.category}, fair ${s.kinds}")
                    if (b.category != Category.OTHER) {
                        newWrong++
                        fail("specific and wrong", s, "${b.category}, fair ${s.kinds}")
                    }
                }
                if (a.category != Category.OTHER && a.category in s.kinds) {
                    rightSpecific++
                    if (b.category == Category.OTHER) {
                        toGeneral++
                        fail("right specific kinds that became General", s, "was ${a.category}")
                    }
                }
            }
            for ((tier, count) in listOf(WatchTier.HOLDING to holding, WatchTier.WATCHING to watching)) {
                val was = a.symbols.distinct().filter { rings(s, a, it, before, tier) }
                val now = b.symbols.distinct().filter { rings(s, b, it, after, tier) }
                val own = if (s.wanted) subjects else emptySet()
                count.add(was, now, own, isFiling = s.story.feedKind.isNse)
                if (tier == WatchTier.HOLDING) (now - own).forEach { fail("unwanted Holding alerts", s, "$it, ${b.category}") }
                if (tier == WatchTier.WATCHING && !s.story.feedKind.isNse) {
                    (was.filter { it in own } - now.toSet()).forEach { fail("wanted Watching alerts lost", s, "$it, ${b.category}") }
                }
            }
            if (!s.wanted) continue
            val filing = if (s.story.feedKind.isNse) 1 else 0
            for (symbol in subjects) {
                if (symbol !in a.symbols || !rings(s, a, symbol, before)) continue
                rang[filing]++
                if (symbol in b.symbols && rings(s, b, symbol, after)) continue
                silenced[filing]++
                val why = if (symbol !in b.symbols) "stock dropped" else "${a.category} now ${b.category}"
                fail(if (filing == 1) "wanted filing alerts lost" else "wanted Holding alerts lost", s, "$symbol, $why")
            }
            if (rings(s, a, null, before)) {
                marketRang++
                if (!rings(s, b, null, after)) {
                    marketLost++
                    fail("wanted market-wide alerts lost", s, "${a.category} now ${b.category}")
                }
            }
        }
        val lostRate = Rate(lost, had)
        val oldKinds = Rate(oldNotBorne, kindJudged)
        val newKinds = Rate(newNotBorne, kindJudged)
        val wrong = Rate(newWrong, kindJudged)
        val general = Rate(toGeneral, rightSpecific)
        val alerts = Rate(silenced[0], rang[0])
        val limits = listOf(
            Limit("Tags that are not subjects, at most 8%", "$oldBad", "$newBad", newBad.percent <= 8.0),
            Limit("... and at most half the old rules'", "$oldBad", "$newBad", newBad.percent <= oldBad.percent / 2),
            Limit("True subjects lost, at most 3%", "had $had", "lost $lostRate", lostRate.percent <= 3.0),
            Limit("... of them named in the headline, none", "had $had", "lost $lostNamed", lostNamed == 0),
            Limit("Kinds not borne out, at most 13%", "$oldKinds", "$newKinds", newKinds.percent <= 13.0),
            Limit("Specific and wrong, at most 8%", "${Rate(oldWrong, kindJudged)}", "$wrong", wrong.percent <= 8.0),
            Limit("Right specific kinds become General, at most 5%", "right $rightSpecific", "$general", general.percent <= 5.0),
            Limit("Wanted Holding alerts lost, filings apart, at most 5%", "rang ${rang[0]}", "lost $alerts", alerts.percent <= 5.0),
            Limit("Wanted filing alerts lost, none", "rang ${rang[1]}", "lost ${silenced[1]}", silenced[1] == 0),
            Limit("Wanted market-wide alerts lost, at most 2", "rang $marketRang", "lost $marketLost", marketLost <= 2),
        )
        val figures = listOf(
            Figure("Unwanted Holding alerts", "${holding.oldUnwanted}", "${holding.newUnwanted}"),
            Figure("Wanted Holding alerts rung", "${holding.oldWanted}", "${holding.newWanted}"),
            Figure("Wanted Watching alerts lost, filings apart", "rang ${watching.had}", "lost ${Rate(watching.lost, watching.had)}"),
            Figure("Unwanted Watching alerts", "${watching.oldUnwanted}", "${watching.newUnwanted}"),
            Figure("Wanted Watching alerts rung", "${watching.oldWanted}", "${watching.newWanted}"),
        )
        return GateResult(limits, figures, failing, found)
    }

    /** Alerts at one tier over every tag, wanted when the story is and the stock is its subject. */
    private class Rung {
        var oldWanted = 0
        var newWanted = 0
        var oldUnwanted = 0
        var newUnwanted = 0

        /** Wanted ones the old rules rang, filings apart, and those of them now silent. */
        var had = 0
        var lost = 0

        fun add(was: List<String>, now: List<String>, own: Set<String>, isFiling: Boolean) {
            oldWanted += was.count { it in own }
            newWanted += now.count { it in own }
            oldUnwanted += was.count { it !in own }
            newUnwanted += now.count { it !in own }
            if (isFiling) return
            had += was.count { it in own }
            lost += was.count { it in own && it !in now }
        }
    }

    /**
     * The old rules' tags under today's symbols. One "Tata Motors" tag stood for both companies the share
     * became, so it is read as the commercial one where only that is labelled.
     */
    private fun mapped(symbols: List<String>, s: Labelled): List<String> = SymbolRenames.current(
        symbols.map {
            val commercialOnly = it == "TATAMOTORS" && TataMotors.COMMERCIAL in s.stocks && TataMotors.PASSENGER !in s.stocks
            if (commercialOnly) TataMotors.COMMERCIAL else it
        },
    )

    /**
     * Whether the story would ring 15 minutes after publication with [stock] the only one followed, at [tier], or
     * none for a market-wide alert: no quiet hours, cap or grouping.
     */
    private fun rings(s: Labelled, got: Intake, stock: String?, rules: IntakeRules, tier: WatchTier = WatchTier.HOLDING): Boolean {
        val row = s.story
        val candidate = AlertCandidate(
            row.id, row.id, row.title, row.link, row.sourceName, got.category, row.tier, row.publishedAt, got.symbols,
            named = SymbolRenames.current(rules.headlineSubjects(row)),
            noiseFor = rules.noise(row, got),
        )
        return NotificationPolicy.select(
            listOf(candidate),
            stock?.let { mapOf(it to tier) }.orEmpty(),
            emptySet(),
            AlertSettings(quietFrom = LocalTime.MIDNIGHT, quietUntil = LocalTime.MIDNIGHT),
            row.publishedAt + 15 * 60_000L,
            firstRun = false,
        ).isNotEmpty()
    }
}
