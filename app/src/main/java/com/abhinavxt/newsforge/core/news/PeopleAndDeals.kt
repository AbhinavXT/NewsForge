package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.tag.SymbolSpan
import java.util.Locale

enum class Direction { IN, STAYS, OUT }

/** Someone taking, keeping or leaving a post. A headline may give only a surname, or only the post. */
data class PostChange(
    val person: Set<String>,
    val posts: Set<String>,
    val direction: Direction,
    /** Only proposed or expected so far. */
    val tentative: Boolean,
    /** The part of the company it is in: "CEO of the retail arm". */
    val part: Set<String>,
) {
    /** Could be one change: nothing given by both differs. */
    fun fits(o: PostChange): Boolean = direction == o.direction && tentative == o.tentative && part == o.part &&
        within(person, o.person) && (posts.isEmpty() || o.posts.isEmpty() || posts.any { it in o.posts })

    /** One change: the same person, or a post that only one can hold. */
    fun matches(o: PostChange): Boolean = fits(o) &&
        (person.any { it in o.person } || posts.any { it in o.posts && it !in PeopleAndDeals.SHARED_POSTS })
}

enum class DealKind { SALE, VENTURE, MERGER, PURCHASE, TENDER, PARTNERSHIP }

enum class DealStage { OFF, COMPLETED, APPROVED, CONSIDERED, BID, WON, AGREED }

/** What the company does with whom. [stage] is null when the headline does not say how far it is. */
data class Deal(
    val kind: DealKind,
    val stage: DealStage?,
    /** Who gave the approval, so that a board's and a regulator's stay two. */
    val by: Set<String>,
    /** The counterparty, or the project of a tender. */
    val party: Set<String>,
    val purpose: Set<String>,
) {
    /** Two deals, or two steps of one. */
    fun differs(o: Deal): Boolean = kind == o.kind &&
        ((stage != null && o.stage != null && (stage != o.stage || by != o.by)) || !within(party, o.party) ||
            (purpose.isNotEmpty() && o.purpose.isNotEmpty() && purpose.none { it in o.purpose }))

    fun matches(o: Deal): Boolean = kind == o.kind && stage != null && stage == o.stage &&
        party.any { it in o.party } && !differs(o)
}

/** One set holds nothing the other lacks, or says nothing. */
internal fun <T> within(a: Set<T>, b: Set<T>) = a.isEmpty() || b.isEmpty() || a.containsAll(b) || b.containsAll(a)

/** Reads from a headline who takes or leaves which post, and which deal it tells of. */
internal object PeopleAndDeals {

    /** Posts several people hold at once, so the post alone does not say who. */
    val SHARED_POSTS = setOf("director", "head", "president")

    fun changes(text: String, names: List<IntRange>): List<PostChange> {
        if (!speaksOf(CHANGE, text)) return emptyList()
        val found = LinkedHashSet<PostChange>()
        // Company names are cut out, but still stand between the words around them.
        val masked = mask(text, names)
        for (clause in clauses(masked)) {
            val posts = POSTS.flatMap { (id, regex) -> regex.findAll(clause).map { it.range to id } }
            // "Managing director" and "MD & CEO" are read first, so the "director" in them is not another post.
            val own = posts.filterNot { (range, id) -> id == "director" && posts.any { it.second != id && range.first in it.first } }
            val verbs = VERBS.flatMap { v -> v.regex.findAll(clause).map { it.range to v } }.sortedBy { it.first.first }
            val people = people(mask(clause, own.map { it.first } + verbs.map { it.first }))
            val tentative = TENTATIVE.containsMatchIn(clause)
            val part = PART.findAll(clause).mapTo(HashSet()) { it.groupValues[1].lowercase(Locale.US) }
            for ((range, verb) in verbs) {
                val before = people.lastOrNull { it.first.last < range.first && verbs.none { v -> v.first.first in it.first.last until range.first } }
                val after = people.firstOrNull { it.first.first > range.last && verbs.none { v -> v.first.first in range.last + 1..it.first.first } }
                val person = (if (verb.personAfter) after ?: before else before ?: after.takeIf { verb.direction == Direction.IN })?.second.orEmpty()
                // The posts nearer to this verb than to another one.
                val held = own.filter { (at, _) -> verbs.minBy { gap(it.first, at) }.first == range }.mapTo(HashSet()) { it.second }
                    .ifEmpty { if (verbs.size == 1) own.mapTo(HashSet()) { it.second } else emptySet() }
                if (person.isNotEmpty() || held.isNotEmpty()) found += PostChange(person, held, verb.direction, tentative, part)
            }
        }
        return found.filter { it.posts.isNotEmpty() || it.direction != Direction.IN }
    }

    fun deal(text: String, spans: List<SymbolSpan>, symbol: String): Deal? {
        if (!speaksOf(DEAL, text)) return null
        val kind = KINDS.firstOrNull { it.second.containsMatchIn(text) }?.first ?: return null
        val tender = kind == DealKind.TENDER
        val stage = STAGES.firstOrNull { (stage, regex) ->
            (tender || (stage != DealStage.BID && stage != DealStage.WON)) && (!tender || stage != DealStage.AGREED) && regex.containsMatchIn(text)
        }?.first
        val others = spans.filter { it.symbol != symbol }
        val masked = mask(text, spans.map { it.start until it.end })
        val party = others.mapTo(HashSet()) { it.symbol }
        fun add(phrase: String) = names(phrase).filterTo(party) { it.isNotEmpty() }
        if (tender) {
            PROJECT.findAll(masked).forEach { add(it.groupValues[1]) }
        } else {
            WITH.findAll(masked).forEach { add(it.groupValues[1]) }
            // "Safran and L&T sign", "L&T, Safran to form".
            BESIDE.findAll(masked).forEach { add(it.groupValues[1] + " " + it.groupValues[2]) }
        }
        val purpose = if (kind == DealKind.PARTNERSHIP || kind == DealKind.VENTURE) {
            PURPOSE.findAll(masked).flatMap { m -> EventFacts.tokens(m.groupValues[1]) }.map { NewsWords.SAME[it] ?: it }
                .filterNot(::plain).toSet()
        } else {
            emptySet()
        }
        val by = if (stage == DealStage.APPROVED) APPROVER.findAll(text).mapTo(HashSet()) { it.value.lowercase(Locale.US).removeSuffix("s") } else emptySet()
        return Deal(kind, stage, by, party, purpose - party)
    }

    /** What moved the share price, in the headline's own telling words: "after Tejas engine deal". */
    fun cause(text: String, names: List<IntRange>): Set<String> {
        if (!PRICE.containsMatchIn(text)) return emptySet()
        val phrase = CAUSE.find(mask(text, names))?.groupValues?.get(1) ?: return emptySet()
        return EventFacts.tokens(phrase).map { NewsWords.SAME[it] ?: it }.filterNotTo(HashSet(), ::plain)
    }

    private fun clauses(text: String) = CLAUSE_END.split(text).filter { it.isNotBlank() }

    /** Runs of capitalised words that are neither general, nor a post, nor a place. */
    private fun people(text: String): List<Pair<IntRange, Set<String>>> = RUN.findAll(mask(text, WORD.findAll(text).filter { w ->
        w.value[0].isLowerCase() || EventFacts.tokens(w.value).let { t -> (t.isEmpty() && w.value.length > 1) || t.any(::plain) }
    }.map { it.range }.toList())).map { m -> m.range to if (m.value.endsWith("s") && m.value.dropLast(1).last() in "'’") emptySet() else names(m.value) }.filter { it.second.isNotEmpty() }.toList()

    private fun names(phrase: String) = WORD.findAll(phrase).filter { it.value[0].isUpperCase() }
        .flatMap { EventFacts.tokens(it.value) }.filterNot(::plain).toSet()

    private fun plain(word: String) = NewsWords.isGeneral(word) || word in NewsWords.FILLER || word.all(Char::isDigit)

    /** A quick look before the slower patterns, as most headlines speak of neither. */
    private fun speaksOf(stems: List<String>, text: String): Boolean {
        val lower = text.lowercase(Locale.US)
        return stems.any { it in lower }
    }

    private fun gap(a: IntRange, b: IntRange) = if (a.last < b.first) b.first - a.last else a.first - b.last

    private fun mask(text: String, ranges: List<IntRange>): String {
        if (ranges.isEmpty()) return text
        val chars = text.toCharArray()
        for (r in ranges) for (i in r) chars[i] = '¦'
        return String(chars)
    }

    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    /** [personAfter]: "names X", against "X named". */
    private class Verb(val direction: Direction, val personAfter: Boolean, pattern: String) {
        val regex = regex("\\b(?:$pattern)\\b")
    }

    private val CHANGE = listOf("appoint", "names", "named", "elevat", "promot", "join", "charge", "over", "term", "resign", "step", "quit", "retir", "exit", "hire", "ropes", "successor", "sack", "extension")
    private val VERBS = listOf(
        Verb(Direction.STAYS, true, "re-?appoints?|re-?appointment"),
        Verb(Direction.STAYS, false, "re-?appointed|(?:(?:another|new|fresh|second|third|fourth)\\s+)(?:[\\w-]+\\s+){0,2}term|term extended|extension"),
        Verb(Direction.IN, true, "(?<!re-)appoints?|(?<!re-)appointment|names|elevates|promotes|hires|ropes in"),
        Verb(Direction.IN, false, "(?<!re-)appointed|named|elevated|promoted|joins|takes? charge|takes? over|assumes charge|hired|successor"),
        Verb(Direction.OUT, false, "resigns?|resigned|resignation|steps? down|stepped down|stepping down|quits?|retires?|retired|retirement|retiring|exits?|sacked"),
    )
    private val POSTS = listOf(
        "ceo" to regex("\\b(?:ceo|chief executive(?: officer)?)\\b"),
        "md" to regex("\\b(?:md|managing director)\\b"),
        "cfo" to regex("\\b(?:cfo|chief financial officer|finance chief|finance head)\\b"),
        "coo" to regex("\\b(?:coo|chief operating officer)\\b"),
        "cto" to regex("\\b(?:cto|chief technology officer)\\b"),
        "cio" to regex("\\b(?:cio|chief (?:information|investment) officer)\\b"),
        "cro" to regex("\\b(?:cro|chief (?:risk|revenue) officer)\\b"),
        "chro" to regex("\\b(?:chro|chief (?:human resources|people|hr) officer|hr (?:head|chief))\\b"),
        "chair" to regex("\\b(?:chair(?:man|woman|person)?|cmd)\\b"),
        "secretary" to regex("\\bcompany secretary\\b"),
        "president" to regex("\\b(?:vice[\\s-])?president\\b"),
        "head" to regex("\\bhead of\\b|\\b(?:country|business|zonal) head\\b"),
        "director" to regex("\\bdirectors?\\b"),
    )
    private val TENTATIVE = regex("\\b(?:propos\\w+|recommend\\w*|likely|may|could|consider\\w*|seeks?|mulls?|search\\w*|shortlist\\w*|front-?runner|in talks)\\b")
    private val PART = regex("\\b(\\w+)\\s+(?:arm|unit|subsidiary|division|business)\\b")
    private val CLAUSE_END = Regex("[;:|?!]|\\s[-–—]\\s")
    private val WORD = Regex("[A-Za-z][A-Za-z.’'-]*")
    private val RUN = Regex("[A-Z][A-Za-z.’'-]*(?:\\s+[A-Z][A-Za-z.’'-]*){0,4}")

    private val DEAL = listOf("stake", "acqui", "takeover", "take over", "merg", "amalgam", "joint", "jv", "partner", "pact", "mou", "tie", "collaborat", "team", "join", "tender", "programme", "buy", "bought", "divest", "sell", "sold", "deal", "agreement")
    private val KINDS = listOf(
        DealKind.SALE to regex("\\b(?:sells?|sold|selling|divest\\w*|offloads?|exits?|(?:stake|share) sale)\\b.*\\b(?:stake|unit|arm|business|holding)\\b|\\bstake sale\\b"),
        DealKind.PURCHASE to regex("\\b(?:(?:buy|acquire|pick|take|purchase|hike|raise)\\w*\\b.*\\bstake|stake (?:purchase|buy|acquisition))\\b"),
        DealKind.VENTURE to regex("\\b(?:joint venture|jvs?)\\b"),
        DealKind.MERGER to regex("\\b(?:merg(?:e|es|er|ing)|amalgamat\\w+)\\b"),
        DealKind.PURCHASE to regex("\\b(?:acqui(?:re[sd]?|ring|sition)|take ?over|buyout|buys|to buy|bought)\\b"),
        DealKind.TENDER to regex("\\b(?:tenders?|programmes?)\\b"),
        DealKind.PARTNERSHIP to regex("\\b(?:partner\\w*|pact|mou|tie[sd]?[\\s-]?up|collaborat\\w+|teams? up|joins? hands|(?:deal|agreement) with)\\b"),
    )
    private val STAGES = listOf(
        DealStage.OFF to regex("\\b(?:call(?:s|ed)? off|scrap\\w*|terminat\\w+|cancel\\w*|drops?|shelv\\w+|abandon\\w*|walks? away|end(?:s|ed)?)\\b"),
        DealStage.COMPLETED to regex("\\b(?:complet\\w+|conclud\\w+|clos(?:es|ed)|wraps? up|finali[sz]\\w+)\\b"),
        DealStage.APPROVED to regex("\\b(?:approv\\w+|nod|clear(?:s|ed|ance))\\b"),
        DealStage.CONSIDERED to regex("\\b(?:talks?|mull\\w*|consider\\w*|explor\\w+|eye(?:s|ing)?|weigh\\w*|may|might|could|likely|plan(?:s|ning)?|propos\\w+|interested|seeks?|keen)\\b"),
        DealStage.WON to regex("\\b(?:w[io]ns?|bag(?:s|ged)?|award\\w*|secur(?:es|ed)|gets?|clinch\\w*)\\b"),
        DealStage.BID to regex("\\b(?:bid(?:s|ding|der)?|submits?)\\b"),
        DealStage.AGREED to regex(
            "\\b(?:sign(?:s|ed)?|ink(?:s|ed)?|agree[sd]?|to (?:acquire|buy|form|set up|merge|sell|pick up|partner)|acquire[sd]|buys?|bought|sells|sold|picks? up|" +
                "forms?|formed|partner(?:s|ed) with|tie[sd] up|teams up|joins hands|enters|collaborates|(?:after|on)\\b.*\\b(?:deal|pact|agreement|mou))\\b",
        ),
    )
    private val APPROVER = regex("\\b(?:board|shareholders?|lenders|creditors|govt|government|cabinet|${NewsWords.AUTHORITIES.joinToString("|")})\\b")
    private const val PHRASE = "\\s+([^,;:|?!()—–¦]*?)(?=[,;:|?!()—–¦]|\\s-\\s|\\b(?:from|to|by|in|at|on|under|through|via|after|as|with|worth|over|of|for|and|amid)\\b|$)"
    private val WITH = regex("\\b(?:with|between|(?:stake|purchase|acquisition|holding|stake sale) in|(?:acquir(?:e|es|ed|ing)|buys?)(?![^,;:]*\\bstake in\\b)|(?:acquisition|takeover|buyout|purchase) of|take ?over|merges?)$PHRASE")
    private val BESIDE = Regex("(?:^|[;:|]\\s*)([A-Z][\\w.-]*(?:\\s+[A-Z][\\w.-]*){0,2})\\s*(?:,|&|\\band\\b)\\s*¦|¦\\s*(?:,|&|\\band\\b)\\s*([A-Z][\\w.-]*)")
    private val PROJECT = regex("((?:[\\w-]+\\s+){1,3})(?:tender|project|programme|plant|corridor)\\b")
    private val PURPOSE = regex("\\b(?:for|on|to (?:build|develop|make|supply|offer))$PHRASE")
    private val PRICE = regex("\\b(?:shares?|stocks?|scrip)\\b")
    private val CAUSE = regex("\\b(?:after|on|as|following)\\s+([^;:|?!]*)")
}
