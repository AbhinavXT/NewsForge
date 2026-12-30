package com.abhinavxt.newsforge.core.tag

import com.abhinavxt.newsforge.core.feed.FeedKind

/**
 * The stocks a story is about, which are the ones it is stored under. A name an article only mentions
 * (a market wrap, a peer, a broker) is left out: every reader of the tags takes it for the subject.
 */
object StoryStocks {

    /** How much of a summary is read, and stored, so that a stored story can be tagged again. */
    const val SUMMARY_CHARS = 600

    /** How far into the summary an open list's names are taken from. */
    private const val LIST_CHARS = 300

    /** How many companies make a summary a list. */
    private const val LISTED = 3

    fun of(title: String, summary: String?, feedKind: FeedKind, lexicon: SymbolLexicon): List<String> {
        if (feedKind.isNse) return listOfNotNull(filer(title, lexicon))

        val spans = lexicon.spans(title)
        val about = spans.filterNot { isBystander(title, it) }
        val named = about.map { it.symbol }.distinct()
        val text = summary?.take(SUMMARY_CHARS)
        if (text.isNullOrBlank()) return named

        val inSummary = lexicon.match(text, inSummary = true)
        // "6 stocks to turn ex-date": the headline counts them and the summary names them.
        if (COUNTED.containsMatchIn(title)) return (named + fuller(title, spans, inSummary, lexicon) + inSummary).distinct()

        val shortened = fuller(title, spans, inSummary, lexicon)
        val customers = about.filter { isCustomer(title, it) }
        val hasSubject = customers.size < about.size
        val isMarket = MARKET.containsMatchIn(title)
        val list = if (OPEN_LIST.containsMatchIn(title) && (hasSubject || !isMarket)) {
            lexicon.match(text.take(LIST_CHARS), inSummary = true)
        } else {
            emptyList()
        }
        // "This smallcap bags an order": the one company the headline will not name.
        val unnamed = if (!hasSubject && !isMarket && ONE_UNNAMED.containsMatchIn(title)) {
            // Not the customer, nor the broker or lender the headline already ruled out.
            listOfNotNull(inSummary.firstOrNull { symbol -> spans.none { it.symbol == symbol } })
        } else {
            emptyList()
        }
        val found = (named + shortened + unnamed + list).distinct()
        // A headline of no company and no market, over a summary that lists some: they are what it is about.
        // Two may be only a deal's parties or an aside.
        return if (found.isEmpty() && spans.isEmpty() && !isMarket && inSummary.size >= LISTED) inSummary else found
    }

    /**
     * The stocks the headline itself is of: those it names in full, and those it calls by a short name that the
     * [summary] settles ("Reliance", "Info Edge"). A company only the summary mentions is not among them.
     */
    fun inHeadline(title: String, summary: String?, lexicon: SymbolLexicon): List<String> {
        val spans = lexicon.spans(title)
        val named = spans.filterNot { isBystander(title, it) }.map { it.symbol }
        val text = summary?.take(SUMMARY_CHARS)
        if (text.isNullOrBlank()) return named.distinct()
        return (named + fuller(title, spans, lexicon.match(text, inSummary = true), lexicon)).distinct()
    }

    /** A filing is its company's, whatever else it names, and however odd the ticker is as a word. */
    private fun filer(title: String, lexicon: SymbolLexicon): String? =
        title.substringBefore(" — ").trim().takeIf { lexicon.knows(it) }

    /** Summary companies the headline calls by their own first word or ticker: "Reliance to acquire". */
    private fun fuller(title: String, spans: List<SymbolSpan>, inSummary: List<String>, lexicon: SymbolLexicon): List<String> {
        val taken = spans + lexicon.arms(title)
        val words = WORD.findAll(title)
            .filter { w -> w.value.first().isUpperCase() && taken.none { w.range.first in it.start until it.end } }
            .map { it.value.lowercase() }
            .filter { it.length >= 3 && it !in SHARED_WORDS }
            .toSet()
        return inSummary.filter { symbol -> lexicon.shortNames(symbol).any { it in words } }
    }

    /** Named as the broker, the lender, the holder of a pledge or the host of a meeting. */
    private fun isBystander(title: String, span: SymbolSpan): Boolean {
        if (BrokerOrLender.isOnly(title, span)) return true
        val before = title.substring(0, span.start)
        return PLEDGED_WITH.containsMatchIn(before) || HOST.containsMatchIn(before)
    }

    private fun isCustomer(title: String, span: SymbolSpan): Boolean =
        ORDER_FROM.containsMatchIn(title.substring(0, span.start)) || ITS_ORDER.containsMatchIn(title.substring(span.end))

    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private val WORD = Regex("[A-Za-z0-9&]+")

    private val PLEDGED_WITH = regex("\\bpledge[sd]?\\b.*\\bwith\\s+(?:the\\s+)?$")
    private val HOST = regex("\\battend(?:s|ing)?\\s+(?:the\\s+)?$")

    private val ORDER_FROM = regex("\\b(?:orders?|contracts?|deal)\\b[^,;:]{0,30}?\\bfrom\\s+(?:the\\s+)?$")
    private val ITS_ORDER = regex("^\\s+(?:orders?|contract)\\b")

    // "Sells 4.85 lakh shares" counts shares, not companies.
    private const val BETWEEN = "(?:(?!(?:lakh|crore|cr|million|mn|billion|bn)\\b)[\\w&’'-]+\\s+){0,4}?"
    private val COUNTED = regex(
        "\\b(?:\\d+|two|three|four|five|six|seven|eight|nine|ten)\\s+$BETWEEN(?:stocks|companies|issues)\\b(?!\\s+markets?)" +
            "|\\b(?:these|which|other)\\s+$BETWEEN(?:stocks|shares|companies|issues)\\b(?!\\s+markets?)" +
            "|\\b[\\w-]+-linked stocks\\b",
    )
    private val OPEN_LIST = regex(
        "\\band (?:others?|more)\\b|&\\s?more\\b|\\bstocks?\\s+(?:to|in)\\b|\\brecord dates?\\b.*\\b(?:week|today|tomorrow)\\b|\\bamong\\b",
    )
    private val MARKET = regex(
        "\\b(?:sensex|nifty|stock markets?|share markets?|markets|indices|wall street|nikkei|d-?street|opening bell|closing bell)\\b",
    )
    private val ONE_UNNAMED = regex(
        "\\b(?:stock|company|firm|psu|maker|(?:small|mid|large|micro)-?cap|penny|multibagger|shares)\\b(?!\\s+(?:markets?|exchange|split|broker))" +
            // "Board approves large order": a board with no company named is that of the one in the summary.
            "|^(?:the\\s+)?board\\s+(?:approves|clears|okays|recommends|declares|to (?:meet|consider))\\b",
    )

    /** First words that many unrelated companies, or whole houses of them, share. */
    private val SHARED_WORDS = (
        "bank india indian the national hindustan bharat union new state central power oil steel global " +
            "tata adani bajaj jsw birla aditya mahindra godrej"
        ).split(" ").toSet()
}

/** A company a headline names only as the one giving advice or money. Shared with the stock's News tab. */
internal object BrokerOrLender {

    fun isOnly(title: String, span: SymbolSpan): Boolean {
        val before = title.substring(0, span.start)
        val after = title.substring(span.end)
        val arm = BROKING_ARM.find(after)
        if (arm != null && (ADVISES.containsMatchIn(after.substring(arm.range.last + 1)) || ATTRIBUTED.containsMatchIn(before))) return true
        return RECOMMENDS.containsMatchIn(after) || LENDS.containsMatchIn(after) ||
            (BORROWED_FROM.containsMatchIn(before) && !ACTED_AGAINST.containsMatchIn(before))
    }

    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private val BROKING_ARM = regex("^(?:['’]s)?[\\s-]+(?:securities|research|institutional equities)\\b")
    private val ADVISES = regex(
        "^[^:;|]{0,30}?\\b(?:recommends?|says|sees|suggests|expects|advises|initiates|maintains|retains|upgrades|downgrades|picks|bets|prefers)\\b",
    )
    private val ATTRIBUTED = regex("(?:\\b(?:says|by|according to)|:)\\s*$")
    private val RECOMMENDS = regex(
        "^\\s+(?:(?:recommends?|says|suggests|advises)\\s+(?:to\\s+)?(?:buy(?:ing)?|sell(?:ing)?|avoid(?:ing)?|subscrib\\w+|hold(?:ing)?|accumulat\\w+)\\b|initiates coverage\\b)",
    )
    private val LENDS = regex(
        "^(?:['’]s)?\\s+(?:(?:(?:a|rs\\.?|inr|₹|\\$)\\s?)?(?:[\\d,.]+\\s?(?:crore|cr|lakh|billion|million|bn|mn)?\\s+)?loans? to|lends?\\b[^,;:]{0,30}?\\bto)\\s+(?-i:[A-Z][a-z])",
    )
    private val BORROWED_FROM = regex("(?<!\\b(?:home|car|auto|personal|education|gold) )\\b(?:loans?|funding|financing|credit line|debt)\\b[^,;:]{0,30}?\\bfrom\\s+(?:the\\s+)?$")

    /** "RBI orders Rs 100 crore fine on loans from": an authority acts on the loans, and no borrower is named. */
    private val ACTED_AGAINST = regex(
        "^\\W*(?:rbi|reserve bank(?: of india)?|sebi|ed|cbi|sfio|cci|regulator|govt|government|(?:supreme |high )?court|tribunal)\\s+(?:to\\s+)?(?:\\w+\\s+){0,2}?" +
            "(?:(?:rs\\.?|inr|₹)\\s?[\\d,.]+\\s?(?:crore|cr|lakh|million|mn|billion|bn)?\\s+)?(?:fine[sd]?|penalt(?:y|ies)|prob(?:es?|ing)|curbs?|ban|crackdown|investigation|fraud|irregularities|lapses)\\s+" +
            "(?:on|over|into|in|for|against)\\s+(?:(?:some|certain|its|bad|unsecured|retail|corporate|home|car|auto|gold|personal|education|digital|small|illegal|fraudulent)\\s+){0,2}" +
            "(?:loans?|funding|financing|credit line|debt)\\s+from\\s+(?:the\\s+)?$",
    )
}
