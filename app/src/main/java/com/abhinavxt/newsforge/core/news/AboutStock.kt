package com.abhinavxt.newsforge.core.news

import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import com.abhinavxt.newsforge.core.tag.TataMotors
import com.abhinavxt.newsforge.core.tag.SymbolSpan

/**
 * Whose story it is, on one stock's News tab. A story is tagged with a company its article only mentions, so
 * the tag does not say. For display only: tags are not touched.
 */
enum class About {
    /** Its own filing, or a headline that names it as more than the broker or lender of the story. */
    OWN,

    /** The headline names no company the app knows; a company can go by a name the app lacks. */
    UNNAMED,

    /** The headline is of another company. */
    ANOTHERS,
}

internal object AboutStock {

    fun of(v: NewsVersion, symbol: String, lexicon: SymbolLexicon): About {
        if (v.feedKind.isNse) return if (symbol in v.tags) About.OWN else About.ANOTHERS
        // Here "SBI Securities" still names SBI: the arm's IPO is its news, and the arm's advice is not.
        val spans = lexicon.spans(v.title) + lexicon.arms(v.title)
        return when {
            spans.any { it.symbol == symbol && !isOnlyBrokerOrLender(v.title, it) } -> About.OWN
            // "Reliance to buy a stake in …": a short name the app does not match, beside one it does.
            hasShortName(v.title, symbol, spans) -> About.UNNAMED
            spans.isNotEmpty() -> About.ANOTHERS
            // The page's stock is listed already, so a new issue is another company's unless it is its own arm's.
            NEW_ISSUE.containsMatchIn(v.title) && !PART.containsMatchIn(v.title) -> About.ANOTHERS
            else -> About.UNNAMED
        }
    }

    /** Whether an entry of versions read as [each] is about the page's company. */
    fun entry(each: List<About>): Boolean = About.OWN in each || About.ANOTHERS !in each

    /**
     * The headline's subject is another listed company, and this one is not in it. False in doubt: when a name
     * the app does not know stands first, or the other company may be of this one's house.
     */
    fun isPassing(title: String, symbol: String, lexicon: SymbolLexicon): Boolean {
        val spans = lexicon.spans(title)
        if (spans.isEmpty() || spans.any { it.symbol == symbol }) return false
        val unknownFirst = WORD.findAll(title.substring(0, spans.first().start))
            .any { it.value.first().isUpperCase() && it.value.lowercase() !in OPENERS }
        return !unknownFirst && spans.none { ofSameHouse(title.substring(it.start, it.end), symbol, lexicon) }
    }

    /** A capitalised word, in no company's name, that begins this one's symbol. */
    private fun hasShortName(title: String, symbol: String, spans: List<SymbolSpan>) = WORD.findAll(title).any { w ->
        w.value.first().isUpperCase() && spans.none { w.range.first in it.start until it.end } && begins(w.value, symbol)
    }

    /** "SBI Card" on the page of SBIN: a subsidiary or a demerged part often carries its parent's first word. */
    private fun ofSameHouse(mention: String, symbol: String, lexicon: SymbolLexicon): Boolean {
        val first = WORD.find(mention)?.value ?: return false
        return begins(first, symbol) || symbol in lexicon.match(first)
    }

    private fun begins(word: String, symbol: String) =
        word.length >= 3 && word.lowercase() !in SHARED_WORDS && house(symbol).startsWith(word, ignoreCase = true)

    /** The two Tata Motors symbols no longer say whose house they are of, as TATAMOTORS did. */
    private fun house(symbol: String) =
        if (symbol == TataMotors.PASSENGER || symbol == TataMotors.COMMERCIAL) "TATAMOTORS" else symbol

    private fun isOnlyBrokerOrLender(title: String, span: SymbolSpan): Boolean {
        val before = title.substring(0, span.start)
        val after = title.substring(span.end)
        val arm = BROKING_ARM.find(after)
        if (arm != null && (ADVISES.containsMatchIn(after.substring(arm.range.last + 1)) || ATTRIBUTED.containsMatchIn(before))) return true
        return RECOMMENDS.containsMatchIn(after) || LENDS.containsMatchIn(after) || BORROWED_FROM.containsMatchIn(before)
    }

    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private val WORD = Regex("\\p{L}+")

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

    private val NEW_ISSUE = regex("\\b(?:ipos?|gmp|grey market|lists at|listing (?:gains?|price|date|day)|(?:market|bourses?) debut)\\b")
    private val PART = regex("\\b(?:subsidiary|arm|unit)\\b")

    /** Capitalised words that may stand before a company's name and name nobody. */
    private val OPENERS = (
        "a an the why how what when where here as after before now just breaking exclusive update updates watch " +
            "shares share stock stocks of psu state run owned private public sector lender lenders firm company major " +
            "giant india s indian q fy results"
        ).split(" ").toSet()

    /** First words that many unrelated companies share. */
    private val SHARED_WORDS = setOf("bank", "india", "indian", "the", "national", "hindustan", "bharat", "union", "new")
}
