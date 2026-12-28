package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the scans found across the universe, and how much of it could be scanned. */
data class ScanResults(
    val universe: Int = 0,
    /** Names with enough daily history on the phone to be judged at all. */
    val withHistory: Int = 0,
    /** Every rule's hits on the newest bar, keyed by rule id. */
    val hits: Map<String, List<ScanHit>> = emptyMap(),
    val loaded: Boolean = false,
    /** Names whose accounts have been read, for a screen that asks about them. */
    val withAccounts: Int = 0,
    /** Names recent enough for the engine to look at, by symbol. */
    val fresh: Map<String, Fresh> = emptyMap(),
    /** Names judged on the price of their company page, having no history. */
    val paged: Set<String> = emptySet(),
    /** The rules these results cover; a rule just chosen is not among them yet. */
    val ran: Set<String> = emptySet(),
    /** Names a bonus, split or the like kept from being judged, by rule id. */
    val leftOut: Map<String, List<LeftOut>> = emptyMap(),
    /** What the delivery and beta figures were worked out from; null when no rule asked for company data. */
    val data: StockData? = null,
    /** Sessions with prices after the newest delivery file. */
    val afterFiles: Int = 0,
    /** Sessions of daily files loaded, where the scans are still loading them. */
    val loadedSessions: Int? = null,
    /** Every NSE stock was scanned, for which no company page is fetched. */
    val wholeMarket: Boolean = false,
    /** Set when an own list was scanned, for which nothing is fetched by itself. */
    val ownList: OwnList? = null,
    /** Why nothing could be scanned at all. */
    val problem: String? = null,
    /** The sectors and industries on the pages of the stocks scanned, when a rule asks for one. */
    val groups: GroupNames = GroupNames(),
) {
    /** How many of an own list's stocks have daily prices, and a saved company page. */
    data class OwnList(val prices: Int, val pages: Int) {
        fun priceNote(universe: Int): String? =
            if (prices >= universe) null else "Prices held for $prices of $universe stocks in this list. Open a stock to load its prices."

        fun pageNote(universe: Int): String? =
            if (pages >= universe) null else "Company figures for $pages of $universe: they come from pages you opened."
    }

    /** Why [rules] cannot be judged in full, or null. */
    fun missingNote(rules: List<ScanRule>): String? {
        val data = data ?: return null
        val queries = rules.mapNotNull { it.formula }
        // A longer window holds every shorter one, so the longest asked for decides.
        val sessions = queries.flatMap { it.operands }.filterIsInstance<Formula.Operand.Of>()
            .filter { it.series == Formula.Series.DELIVERY }.maxOfOrNull { it.period ?: 1 }
        return listOfNotNull(
            sessions?.let { data.deliveryGap(it, afterFiles) },
            "The Nifty's prices could not be read, so no beta is known.".takeIf { data.nifty.isEmpty() && queries.any { it.uses(Formula.Series.BETA) } },
        ).joinToString(" ").ifEmpty { null }
    }

    /**
     * The session the results are for: the latest that at least half the names have reached. One that
     * synced first, or has today's unfinished bar, does not turn all the others into stocks not loaded.
     */
    val sessionMillis: Long? get() = session(fresh, paged)

    /** Names that had what every one of [rules] needs, so that leaving them out means something. */
    fun judged(rules: List<ScanRule>): Int {
        val latest = sessionMillis?.let(::day)
        val out = leftOut(rules).mapTo(HashSet()) { it.symbol }
        if (missingNote(rules) != null || rules.any { it.unreadable != null }) return 0
        return fresh.count { (symbol, fresh) ->
            symbol !in out && rules.all { rule ->
                fresh.bars >= rule.minBars &&
                    (symbol !in paged || rule.accountsOnly) &&
                    // A date or a sector may not be needed, as under "or": what counts is whether the whole had an answer.
                    (if (dated(rule)) rule.id in fresh.answered
                    else (!rule.needsAccounts || fresh.accounts) && (fresh.strength || rule.formula?.facts.orEmpty().none { it in STRENGTH_FACTS })) &&
                    (!rule.wantsLatest || latest == null || day(fresh.lastMillis) >= latest)
            }
        }
    }

    private fun dateFacts(rules: List<ScanRule>) = rules.flatMapTo(HashSet()) { it.formula?.facts.orEmpty() }.apply { retainAll(Formula.DATE_FACTS) }

    /** Whether industry, sector or both are asked for. */
    private fun kinds(rules: List<ScanRule>) = rules.flatMapTo(HashSet()) { rule -> rule.formula?.members.orEmpty().map { it.industry } }

    /** What one stock lacked for those of [rules] it could not be answered on. */
    private fun lacking(fresh: Fresh, rules: List<ScanRule>): Pair<Set<Formula.Fact>, Set<Boolean>> {
        val open = rules.filter { dated(it) && it.id !in fresh.answered }
        // A page that is not there at all is told as accounts not loaded.
        return dateFacts(open) - fresh.dates to if (fresh.accounts) kinds(open) - fresh.groups else emptySet()
    }

    private fun unaskable(rules: List<ScanRule>): Int = fresh.values.count { lacking(it, rules).let { (dates, groups) -> dates.isNotEmpty() || groups.isNotEmpty() } }

    /** How many company pages give no sector or industry, when [rules] ask for one. */
    fun groupsNote(rules: List<ScanRule>): String? {
        val missing = fresh.values.map { lacking(it, rules).second }.filter { it.isNotEmpty() }.ifEmpty { return null }
        val kinds = missing.flatten().toSet()
        val what = if (kinds.size > 1) "sector or industry" else if (true in kinds) "industry" else "sector"
        return "${missing.size} could not be checked: the company page gives no $what."
    }

    /** How many stocks no results date is known for, when [rules] ask for one, by which date. */
    fun datesNote(rules: List<ScanRule>): String? {
        val missing = fresh.values.map { lacking(it, rules).first }.filter { it.isNotEmpty() }.groupingBy { it }.eachCount()
        return listOf(
            setOf(Formula.Fact.RESULTS_AGO) to "no results meeting on record",
            setOf(Formula.Fact.RESULTS_IN) to "no results date announced",
            Formula.DATE_FACTS to "no results date announced or meeting on record",
        ).mapNotNull { (dates, why) -> missing[dates]?.let { "$it could not be checked: $why." } }.joinToString(" ").ifEmpty { null }
    }

    /** [datesNote] and [groupsNote]; the Scans page and the Desk both say these. */
    fun gapNote(rules: List<ScanRule>): String? = listOfNotNull(datesNote(rules), groupsNote(rules)).joinToString(" ").ifEmpty { null }

    /** The sectors and industries [rules] name that no company page has; likewise for both. */
    fun nameNote(rules: List<ScanRule>): String? = rules.mapNotNull { groups.note(it.formula) }.distinct().joinToString(" ").ifEmpty { null }

    /** The line naming the session the results are for; offline, it says they come from what the phone holds. */
    fun sessionNote(offline: Boolean): String? = sessionMillis?.let {
        if (offline) "Offline. Results from the data on this phone, for the session of ${date(it)}."
        else "Results for the session of ${date(it)}."
    }

    /** What the screen says above the list about how much was checked, in one note. An empty list says what it lacked itself, by [emptyNote]. */
    fun checkedNote(rule: ScanRule): String? {
        if (rule.id !in ran) return null
        // With nothing listed, [emptyNote] says it.
        val name = nameNote(listOf(rule)).takeUnless { hits[rule.id].isNullOrEmpty() }
        return listOfNotNull(name, countNote(rule)).joinToString(" ").ifEmpty { null }
    }

    private fun countNote(rule: ScanRule): String? {
        if (universe > 0 && judged(listOf(rule)) >= universe) return if (universe == 1) "Checked the 1 stock." else "Checked all $universe stocks."
        if (hits[rule.id].isNullOrEmpty()) return null
        // With a file missing some still match on the rest of the rule, so no count would be true.
        missingNote(listOf(rule))?.let { return listOfNotNull(LeftOut.note(leftOut(listOf(rule))), it).joinToString(" ") }
        val checked = judged(listOf(rule))
        if (!rule.needsAccounts) return checked.takeIf { it < universe }?.let { "Checked $it of $universe stocks. ${unchecked(rule)}" }
        val soFar = if (ownList != null) listOfNotNull("Checked $checked of $universe stocks.", ownList.pageNote(universe)).joinToString(" ")
        else if (wholeMarket) "Checked $checked of $universe stocks. $NOT_FETCHED" else "Checked $checked of $universe companies so far. " +
            if (rule.accountsOnly) "Accounts arrive one every couple of seconds while this page is open."
            else "This one also needs price history, which arrives for a few names at a time."
        return listOfNotNull(LeftOut.note(leftOut(listOf(rule))), gapNote(listOf(rule)), soFar.takeIf { checked + leftOut(listOf(rule)).size + unaskable(listOf(rule)) < universe })
            .joinToString(" ").ifEmpty { null }
    }

    /** What an empty list for [rule] means: nothing passed, or not enough could be looked at. */
    fun emptyNote(rule: ScanRule): String {
        problem?.let { return it }
        if (rule.id !in ran) return "Reading the bars on the phone…"
        if (rule.unreadable != null) return UNREADABLE
        return listOfNotNull(nameNote(listOf(rule)), nothingNote(rule)).joinToString(" ")
    }

    private fun nothingNote(rule: ScanRule): String {
        val strength = rule.formula?.facts.orEmpty().any { it in STRENGTH_FACTS }
        if (strength && fresh.values.none { it.strength } && fresh.values.any { it.bars > STRENGTH_BARS }) {
            return "The Nifty's prices could not be read, so no stock could be compared with it."
        }
        val judged = judged(listOf(rule))
        // With too few sessions loaded nothing was looked at, which is not "no match".
        if (judged == 0 && universe > 0 && loadedSessions != null && rule.minBars > loadedSessions) return "Not checked yet. ${whyNone(rule)}"
        if (judged < universe) {
            val said = when {
                judged > 0 -> "No match among the $judged of $universe stocks checked."
                universe == 1 -> "The 1 stock could not be checked."
                else -> "None of the $universe stocks could be checked."
            }
            return "$said ${if (judged > 0) unchecked(rule) else whyNone(rule)}"
        }
        return sessionMillis?.let { "Nothing matches on ${date(it)}." } ?: "Nothing matches."
    }

    /** [unchecked] where none was looked at, so there is no "rest" to speak of. */
    private fun whyNone(rule: ScanRule) = unchecked(rule).removePrefix(REST_UNCHECKED).removePrefix("For the rest ").replaceFirstChar(Char::uppercase)

    /** Why some stocks were not looked at. */
    fun unchecked(rule: ScanRule): String {
        val out = leftOut(listOf(rule))
        val dated = gapNote(listOf(rule))
        missingNote(listOf(rule))?.let { return listOfNotNull(LeftOut.note(out), dated, it).joinToString(" ") }
        val strength = rule.formula?.facts.orEmpty().any { it in STRENGTH_FACTS }
        val need = if (strength) maxOf(rule.minBars, STRENGTH_BARS + 1) else rule.minBars
        val unsaved = if (rule.needsAccounts) ownList?.pageNote(universe) else null
        val rest = if (unsaved != null) unsaved else if (rule.needsAccounts && ownList != null) {
            REST_UNCHECKED + "their price history has not loaded yet, or is too short."
        } else if (rule.needsAccounts && wholeMarket) NOT_FETCHED else REST_UNCHECKED + if (rule.needsAccounts) {
            "their accounts or price history have not loaded yet. Check again later."
        } else if (wholeMarket && loadedSessions != null && need <= loadedSessions) {
            "they have not traded in the last few days, or they have fewer than the $need sessions this scan needs."
        } else {
            "their latest price history has not loaded yet" +
                (if (need > 1) ", or they have fewer than the $need sessions this scan needs" else "") +
                ". History loads in the background, so check again later."
        }
        return listOfNotNull(LeftOut.note(out), dated, rest.takeIf { judged(listOf(rule)) + out.size + unaskable(listOf(rule)) < universe }).joinToString(" ")
    }

    /** Names that a bonus or the like, and no failed rule, keeps off the list of those passing every one of [rules]. */
    fun leftOut(rules: List<ScanRule>): List<LeftOut> {
        val out = rules.map { leftOut[it.id].orEmpty() }
        if (out.all { it.isEmpty() }) return emptyList()
        val open = rules.mapIndexed { i, rule -> (out[i].map { it.symbol } + hits[rule.id].orEmpty().map { it.symbol }).toSet() }
        return out.flatten().distinctBy { it.symbol }.filter { one -> open.all { one.symbol in it } }.sortedBy { it.symbol }
    }

    /**
     * [accounts] and [strength] say whether those were known for the name; [dates] which results dates were;
     * [groups] whether its industry (true) and sector (false) were; [answered] the ids of the rules asking
     * for a date or a group that could be told true or false.
     */
    data class Fresh(val bars: Int, val lastMillis: Long, val accounts: Boolean, val strength: Boolean, val dates: Set<Formula.Fact> = emptySet(), val groups: Set<Boolean> = emptySet(), val answered: Set<String> = emptySet())

    companion object {
        /** Bars needed before most scans can judge a name; below this it is "filling in". */
        const val MIN_HISTORY = 60

        private const val REST_UNCHECKED = "The rest could not be checked: "

        private const val NOT_FETCHED = "For the rest the company figures are not on this phone, and they are not loaded for all NSE stocks. Choose a Nifty list to load them for its companies."

        const val UNREADABLE = "This scan can't be read, so it matches nothing and never alerts."

        /** Same cut-off the digests use, for the same reason. */
        const val FRESH_BAR_MS = 5L * 24 * 60 * 60 * 1000

        /** The shortest window the lead over the Nifty is measured across. */
        private const val STRENGTH_BARS = 63

        private val DATE = DateTimeFormatter.ofPattern("d MMM", Locale.US).withZone(MarketClock.ZONE)

        fun date(millis: Long): String = DATE.format(Instant.ofEpochMilli(millis))

        fun data(known: Map<String, Map<Formula.Fact, Double>>): StockData? = known.values.firstNotNullOfOrNull { (it as? DatedFacts)?.data }

        /** [missingNote] for scans run without [of]. */
        fun missingNote(rules: List<ScanRule>, known: Map<String, Map<Formula.Fact, Double>>, bars: Map<String, List<Candle>>, nowMillis: Long = System.currentTimeMillis()): String? {
            val data = data(known) ?: return null
            return ScanResults(data = data, afterFiles = data.after(bars.values, nowMillis).size).missingNote(rules)
        }

        /** Whether [rule] reads a results date, a sector or an industry, which many stocks lack. */
        private fun dated(rule: ScanRule): Boolean =
            rule.formula?.let { query -> query.members.isNotEmpty() || query.facts.any { it in Formula.DATE_FACTS } } == true

        private fun answered(rules: List<ScanRule>, own: List<Candle>, facts: Map<Formula.Fact, Double>, gaps: EventGaps?, now: Long): Set<String> {
            val asked = rules.filter(::dated).ifEmpty { return emptySet() }
            val input = ScanInput(own, facts, gaps?.known?.keys.orEmpty(), now)
            return asked.filter { Formula.judge(it.formula!!, input, own.lastIndex) != null }.mapTo(HashSet()) { it.id }
        }

        private fun groups(facts: Map<Formula.Fact, Double>?): Set<Boolean> {
            val page = (facts as? DatedFacts)?.data?.page ?: return emptySet()
            return setOfNotNull(false.takeUnless { page.broadIndustry.isNullOrBlank() }, true.takeUnless { page.industry.isNullOrBlank() })
        }

        private fun day(millis: Long) = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

        private fun session(fresh: Map<String, Fresh>, paged: Set<String>): Long? =
            fresh.filterKeys { it !in paged }.values.map { it.lastMillis }.sortedDescending().let { it.getOrNull((it.size - 1) / 2) }

        val STRENGTH_FACTS = setOf(Formula.Fact.STRENGTH, Formula.Fact.LEAD)

        /**
         * [rules] run over [bars]; those in [priced] have no history and are only asked about their
         * accounts. [checkpoint] is called between stocks, so that a long run can be stopped.
         */
        fun of(
            symbols: Set<String>,
            bars: Map<String, List<Candle>>,
            priced: Map<String, List<Candle>>,
            rules: List<ScanRule>,
            known: Map<String, Map<Formula.Fact, Double>>,
            nowMillis: Long,
            /** By symbol, from [EventGaps.all]. */
            gaps: Map<String, EventGaps> = emptyMap(),
            checkpoint: () -> Unit = {},
        ): ScanResults {
            val onAccounts = rules.filter { it.accountsOnly }
            val since = nowMillis - FRESH_BAR_MS
            // One stock's bars at a time: [bars] may make them as they are asked for.
            fun all() = bars.entries.asSequence() + priced.entries.asSequence()
            val fresh = LinkedHashMap<String, Fresh>()
            for ((symbol, own) in all()) {
                if (own.isEmpty() || own.last().openTimeMillis < since) continue
                val facts = known[symbol].orEmpty().keys
                fresh[symbol] = Fresh(own.size, own.last().openTimeMillis, facts.any { it !in STRENGTH_FACTS && it !in Formula.DATE_FACTS }, Formula.Fact.LEAD in facts, facts.filterTo(HashSet()) { it in Formula.DATE_FACTS }, groups(known[symbol]), answered(rules, own, known[symbol].orEmpty(), gaps[symbol], nowMillis))
            }
            val latest = session(fresh, priced.keys)?.let(::day)
            val leftOut = HashMap<String, MutableList<LeftOut>>()
            val hits = all().flatMap { (symbol, own) ->
                checkpoint()
                val last = fresh[symbol] ?: return@flatMap emptyList()
                val behind = symbol !in priced && latest != null && day(last.lastMillis) < latest
                val asked = (if (symbol in priced) onAccounts else rules).filterNot { behind && it.wantsLatest }
                val facts = known[symbol].orEmpty()
                val moved = gaps[symbol] ?: EventGaps.NONE
                ScanEngine.leftOut(symbol, own, asked, since, facts, moved).forEach { (id, why) -> leftOut.getOrPut(id) { ArrayList() } += why }
                ScanEngine.run(symbol, own, asked, newerThanMillis = since, facts = facts, gaps = moved)
            }.toList().groupBy { it.rule.id }
                .mapValues { (_, list) -> ScanEngine.ranked(list) }
            val data = data(known)
            return ScanResults(
                universe = symbols.size,
                withHistory = bars.count { it.value.size >= MIN_HISTORY },
                hits = hits,
                loaded = true,
                withAccounts = known.count { Formula.Fact.MARKET_CAP in it.value },
                fresh = fresh,
                paged = priced.keys,
                ran = rules.map { it.id }.toSet(),
                leftOut = leftOut,
                data = data,
                afterFiles = data?.after(bars.values, nowMillis)?.size ?: 0,
                groups = if (rules.none { !it.formula?.members.isNullOrEmpty() }) GroupNames() else GroupNames.of(known.values.mapNotNull { (it as? DatedFacts)?.data?.page }),
            )
        }
    }
}
