package com.abhinavxt.newsforge.core.notify

import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.core.news.MinorStories
import com.abhinavxt.newsforge.core.news.NewsVersion
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.tag.SymbolLexicon

/**
 * Stories known to tell a holder nothing, which should not ring: what the News tab folds away, price and
 * quote pages, and routine notices. Hiding a real event is the worst mistake here, so a filing, an official
 * source and an incident are never noise, and a routine notice gives way to anything that is not routine.
 */
object AlertNoise {

    /** The stocks of [v] for which it is noise. [v] carries the companies its headline names. */
    fun of(v: NewsVersion, lexicon: SymbolLexicon = SeedSymbols.LEXICON): Set<String> {
        if (v.feedKind.isNse || v.tier == SourceTier.OFFICIAL || IncidentHeadline.matches(v.title)) return emptySet()
        if (isPage(v.title, lexicon) || isRoutine(v.title)) return v.tags.toSet()
        return v.tags.filterTo(LinkedHashSet()) { MinorStories.isMinor(v, it, lexicon) }
    }

    private fun isPage(title: String, lexicon: SymbolLexicon) = PAGE.containsMatchIn(title) || isOnlyAPrice(title, lexicon)

    /** "PNB Share Price": a name, and nothing said of it. */
    private fun isOnlyAPrice(title: String, lexicon: SymbolLexicon): Boolean {
        val label = PRICE_LABEL.find(title) ?: return false
        val names = lexicon.spans(title)
        if (names.isEmpty()) return false
        val rest = StringBuilder(title.substring(0, label.range.first))
        for (span in names) for (i in span.start until minOf(span.end, rest.length)) rest.setCharAt(i, ' ')
        return rest.none { it.isLetterOrDigit() }
    }

    private fun isRoutine(title: String) =
        ALLOTMENT.containsMatchIn(title) || (ROUTINE.containsMatchIn(title) && !NOT_ROUTINE.containsMatchIn(title))

    private fun regex(vararg patterns: String) = Regex(patterns.joinToString("|"), RegexOption.IGNORE_CASE)

    /** Each is the shape of a page about a share, not words a report of news could hold. */
    private val PAGE = regex(
        // "Karamtara Engineering (NSEI:KARAMTARA) - Stock Analysis"
        "\\((?:[\\w&-]+\\.(?:NS|BO)|(?:NSEI?|BSE):\\s?[\\w&-]+)\\)\\s*[-–|:]?\\s*(?:(?:stock|share)\\s+)?(?:price|analysis)\\s*(?:$|[&|])",
        "\\bstock price & latest news\\b",
        "\\bstock analysis\\s*$",
        "\\barchives\\s*$",
        "\\bshare price analysis\\b",
        "\\bstocks? compared\\s*$",
        "\\bshare price\\s*,.{0,80}\\b(?:stock price|nse/bse)\\b",
        "\\bshare price (?:[-–|]\\s*live\\s+)?(?:nse|bse)\\b",
    )

    private val PRICE_LABEL = regex("(?:\\b(?:limited|ltd|l)\\.?\\s+)?\\b(?:share|stock) price\\s*$")

    private val ALLOTMENT = regex("\\ballotment status\\b")

    private val ROUTINE = regex(
        "\\b(?:agm|egm)\\b", "\\btrading window\\b", "\\bnewspaper (?:ads?|advertisements?|publications?)\\b",
        "\\bcompany secretary\\b", "\\bindependent directors?\\b", "\\bno encumbrances?\\b",
        "\\bregistrar (?:and|&) (?:share )?transfer\\b", "\\bre-?lodge?ment\\b", "\\bpostal ballot\\b", "\\be-voting\\b",
        "\\bbrsr\\b", "\\bannual report\\b", "\\bcp redemption\\b", "\\bconfirms interest payment\\b",
    )

    /** A regulator or court, trouble, or a deal, payout or order that the notice is only the occasion for. */
    private val NOT_ROUTINE = regex(
        "\\b(?:sebi|rbi|nclt|nclat|cbi|sfio|irdai|regulators?|courts?|tribunal)\\b",
        "\\b(?:default\\w*|miss(?:es|ed)|delay\\w*|fail\\w*|frauds?|resign\\w*|quits?|steps? down|remov\\w+|oust\\w*|probes?|raids?|" +
            "reject\\w*|oppos\\w+|halt\\w*|auditors?)\\b",
        "\\b(?:merg\\w+|demerg\\w+|acqui\\w+|takeover|buy-?backs?|bonus|stock split|delist\\w*|ipo|orders?|contracts?)\\b",
    )
}
