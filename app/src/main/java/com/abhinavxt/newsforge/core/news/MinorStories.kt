package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import java.util.Locale

/**
 * Which stories are folded under one line. Folding hides a story behind a tap, so hiding a company event is
 * the worst mistake here: every rule gives way when in doubt.
 */
object MinorStories {

    /** A move of the share price this large is news whatever else the headline is. */
    private const val BIG_MOVE_PERCENT = 5.0

    /** A headline naming this many companies is a round-up. */
    private const val MANY = 4

    fun isMinor(v: NewsVersion, symbol: String, lexicon: SymbolLexicon = SeedSymbols.LEXICON): Boolean {
        if (v.feedKind.isNse || v.tier == SourceTier.OFFICIAL || v.saved) return false
        val title = v.title
        if (CIRCUIT.containsMatchIn(title) || bigMove(title)) return false
        if ((isReference(title) || isRoundUp(v)) && !tellsOfThis(v, symbol, lexicon)) return true
        if (isPassing(v, symbol)) return true
        // Both kinds: a story is not price talk only because the headline does not bear out what it is filed as.
        return v.category == Category.OTHER && displayKind(v) == Category.OTHER && isPriceOnly(title, lexicon)
    }

    /**
     * A label such as "Stocks in focus" or "share price live" over this company's own news: it is the only one
     * named, and the headline has a kind, an event or an amount, or goes on to say something.
     */
    private fun tellsOfThis(v: NewsVersion, symbol: String, lexicon: SymbolLexicon): Boolean {
        if (v.named != listOf(symbol)) return false
        val title = v.title
        val kind = displayKind(v)
        if (kind.isCompanyEvent || kind == Category.RESULTS) return true
        if (Happening.of(title) != null || EventFacts.money(title).isNotEmpty()) return true
        // News follows a price or column label with or without a mark. Other pages go on about themselves
        // ("recruitment for trainees"), so theirs has to be set off.
        val from = NEWS_LABEL.find(title)?.let { it.range.last + 1 }
            ?: LABELS.firstNotNullOfOrNull { it.find(title) }?.let { label -> SEPARATOR.find(title, label.range.last + 1)?.range?.last?.plus(1) }
            ?: return false
        var rest = title.substring(from)
        for (pattern in LABELS) rest = pattern.replace(rest, " ")
        return !isTalk(rest, lexicon, PRICE_WORDS + PAGE_WORDS)
    }

    /**
     * Names another company and not this one, and states nothing. The page's company often goes by a name the
     * list does not know (initials, a brand, a subsidiary), so a story with an event, a figure or a broker's call
     * may well be its own.
     */
    private fun isPassing(v: NewsVersion, symbol: String) = v.named.isNotEmpty() && symbol !in v.named &&
        Happening.of(v.title) == null && !STATED_PERCENT.containsMatchIn(v.title) && EventFacts.money(v.title).isEmpty() &&
        !EventFacts.isBrokerCall(v.title, v.category)

    private fun isReference(title: String) = EventFacts.isReferencePage(title) || REFERENCE.containsMatchIn(title)

    private fun isRoundUp(v: NewsVersion) =
        v.named.size >= MANY || ROUND_UP.containsMatchIn(v.title) || VERSUS.findAll(v.title).count() >= 2

    private fun bigMove(title: String) = MOVES.findAll(title).any { m ->
        val figure = m.groupValues[1].ifEmpty { m.groupValues[2] }
        (figure.toDoubleOrNull() ?: 0.0) >= BIG_MOVE_PERCENT
    }

    /** The headline says the price moved and nothing else: every word of it is one such a line is made of. */
    private fun isPriceOnly(title: String, lexicon: SymbolLexicon): Boolean {
        if (!OF_PRICE.containsMatchIn(title)) return false
        // Wherever it stands: "down Rs 45, 5.6%" and "rise over 2 days by 12%" are moves too.
        if (STATED_PERCENT.findAll(title).any { (it.groupValues[1].toDoubleOrNull() ?: 0.0) >= BIG_MOVE_PERCENT }) return false
        return isTalk(title, lexicon, PRICE_WORDS)
    }

    /** Whether every word of [text] but companies' names is one of [words]. */
    private fun isTalk(text: String, lexicon: SymbolLexicon, words: Set<String>): Boolean {
        val rest = StringBuilder(text)
        for (span in lexicon.spans(text)) for (i in span.start until span.end) rest.setCharAt(i, ' ')
        return WORD.findAll(rest).all { it.value.lowercase(Locale.US) in words }
    }

    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private val CIRCUIT = regex("\\b(?:upper|lower) circuit\\b")

    private const val MOVED = "(?:up|down|ris(?:es?|ing|en)|rose|fall(?:s|ing|en)?|fell|gain(?:s|ed)?|los(?:es?|t)|jump(?:s|ed)?|surg(?:es?|ed)|" +
        "soar(?:s|ed)?|zoom(?:s|ed)?|rall(?:y|ies|ied)|climb(?:s|ed)?|drop(?:s|ped)?|slip(?:s|ped)?|slid(?:es?)?|slump(?:s|ed)?|" +
        "plung(?:es?|ed)|tumbl(?:es?|ed)|tank(?:s|ed)?|crash(?:es|ed)?|declin(?:es?|ed)|shed(?:s)?)"
    private const val FIGURE = "(\\d+(?:\\.\\d+)?)\\s?(?:%|per ?cent\\b)"

    private val STATED_PERCENT = regex(FIGURE)

    /** "Falls nearly 6%" or "6% rally"; "up to 16% returns" is a forecast and no move. */
    private val MOVES = regex("\\b$MOVED\\b[^,;:|?%\\d]{0,20}$FIGURE(?!\\s*(?:returns?|upside|gains? in)\\b)|(?<![\\d.])$FIGURE\\s+(?:rally|jump|surge|gain|fall|drop|slump|crash|plunge|decline)\\b")

    /** Pages beyond those the grouping already knows as ones that report nothing. */
    private val REFERENCE = regex(
        "\\b(?:share|stock) price\\s?[-–|:]\\s?live\\b|\\bstock price (?:&|and) chart|\\bshare price,.{0,80}\\bstock price\\b|" +
            "\\bapplication dates?\\b|\\beligibility criteria\\b",
    )

    private val ROUND_UP = regex(
        "\\bstocks to (?:watch|buy)\\b|\\bstocks in (?:focus|news)(?=\\s*(?::|today\\b|this week\\b))|" +
            "\\btop (?:\\d+ )?(?:gainers|losers|traded)\\b|\\bbuzzing stocks\\b|\\btrade (?:setup|spotlight)\\b|" +
            "\\bmarkets? (?:live|wrap|highlights)\\b|\\btop \\d+\\b[^:|]{0,40}\\bholdings\\b",
    )
    private val VERSUS = regex("\\bvs\\.?(?![a-z])")

    /** What a page or a column is headed by. */
    private val LABELS by lazy { listOf(REFERENCE, ROUND_UP, EventFacts.referencePages) }
    private val NEWS_LABEL = regex(
        "\\b(?:share|stock) price(?:\\s*[-–|:]?\\s*(?:today|live))?(?:\\s+(?:today|live|updates))*|\\bstocks in (?:focus|news)(?:\\s+(?:today|this week))?|" +
            "\\bstocks to (?:watch|buy)(?:\\s+today)?|\\btrade (?:setup|spotlight)|\\bbuzzing stocks",
    )
    private val SEPARATOR = Regex("[:|;—–]|\\s-\\s")

    private val OF_PRICE = regex("\\b(?:shares?|stock|scrip)\\b.*\\b$MOVED\\b|\\b(?:out|under)perform(?:s|ed)?\\b")
    private val WORD = Regex("\\p{L}+")

    private val PRICE_WORDS: Set<String> = (
        "share shares stock scrip price up down rise rises rising rose risen fall falls falling fell fallen gain gains gained " +
            "lose loses lost jump jumps jumped surge surges surged soar soars soared zoom zooms zoomed rally rallies rallied " +
            "climb climbs climbed drop drops dropped slip slips slipped slide slides slid slump slumps slumped plunge plunges plunged " +
            "tumble tumbles tumbled tank tanks tanked crash crashes crashed decline declines declined shed sheds " +
            "outperform outperforms outperformed underperform underperforms underperformed competitors peers market markets sector " +
            "broader overall benchmark weak weakness strong strength amid despite today intraday trade trading session sessions " +
            "day days week weeks month months year high low higher lower record close closes closed closing end ends ended " +
            "open opens opened early late morning afternoon nearly over about around almost per cent percent to at in on by of the a an " +
            "and but as for from rs inr rupees apiece each level mark points pts its s " +
            "monday tuesday wednesday thursday friday saturday sunday " +
            "jan january feb february mar march apr april may jun june jul july aug august sep sept september oct october nov november dec december " +
            "nse bse ns bo"
        ).split(" ").toSet()

    /** What a reference page's own heading goes on with, besides [PRICE_WORDS]. */
    private val PAGE_WORDS: Set<String> = (
        "live quote quotes chart charts updates latest check here full list details analysis history returns overview " +
            "income statement balance sheet cash flow financials exam exams date dates admit card centre centres soon out " +
            "notification application eligibility criteria apply online schedule syllabus pattern result on with lead leads led among"
        ).split(" ").toSet()
}
