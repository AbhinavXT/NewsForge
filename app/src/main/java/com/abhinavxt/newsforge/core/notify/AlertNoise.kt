package com.abhinavxt.newsforge.core.notify

import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.core.news.MinorStories
import com.abhinavxt.newsforge.core.news.NewsVersion
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import java.util.Locale

/**
 * Stories known to tell a holder nothing, which should not ring: what the News tab folds away, price and
 * quote pages, and routine notices. Hiding a real event is the worst mistake here, so a filing, an official
 * source and an incident are never noise. A notice is routine only when its headline says nothing else, and
 * many names make a list only when the headline does.
 */
object AlertNoise {

    /** The stocks of [v] for which it is noise. [v] carries the companies its headline names. */
    fun of(v: NewsVersion, lexicon: SymbolLexicon = SeedSymbols.LEXICON): Set<String> {
        if (v.feedKind.isNse || v.tier == SourceTier.OFFICIAL || IncidentHeadline.matches(v.title)) return emptySet()
        if (isPage(v.title, lexicon) || isRoutine(v, lexicon)) return v.tags.toSet()
        // The News tab folds any headline of many names. What happened to all of them still rings.
        val judged = if (v.named.size > FEW && isOfEach(v.title)) v.copy(named = v.named.take(FEW)) else v
        return v.tags.filterTo(LinkedHashSet()) { MinorStories.isMinor(judged, it, lexicon) }
    }

    private fun isOfEach(title: String) = !LIST.containsMatchIn(title) || ACTED_ON.containsMatchIn(title)

    private fun isPage(title: String, lexicon: SymbolLexicon) = PAGE.containsMatchIn(title) || isOnlyAPrice(title, lexicon)

    /** "PNB Share Price": a name, and nothing said of it. */
    private fun isOnlyAPrice(title: String, lexicon: SymbolLexicon): Boolean {
        val label = PRICE_LABEL.find(title) ?: return false
        val names = lexicon.spans(title).map { it.start until it.end }
        if (names.isEmpty()) return false
        return blank(title, names).substring(0, label.range.first).none { it.isLetterOrDigit() }
    }

    private fun isRoutine(v: NewsVersion, lexicon: SymbolLexicon): Boolean {
        val title = v.title
        if (ALLOTMENT.containsMatchIn(title)) return !TROUBLE.containsMatchIn(title)
        return ROUTINE.containsMatchIn(title) && saysNoMore(v, lexicon)
    }

    /** Whether nothing is left of the headline without its companies, the notice itself, dates and glue words. */
    private fun saysNoMore(v: NewsVersion, lexicon: SymbolLexicon): Boolean {
        val title = v.title
        val names = lexicon.spans(title).map { it.start until it.end }
        val people = (APPOINTED.findAll(title) + DECLARANT.findAll(title)).mapNotNull { it.groups[1] }
            .filterNot { TROUBLE.containsMatchIn(it.value) || OFFICE.containsMatchIn(it.value) }
            .map { it.range }
        val rest = NOTICE.replace(DATE.replace(blank(title, names + people), " "), " ")
        if (rest.any { it.isDigit() || it in FIGURE_SIGNS }) return false
        val own = v.tags.flatMap { lexicon.shortNames(it) }
        return WORD.findAll(rest).map { it.value.lowercase(Locale.US) }.all { it in GLUE || it in own }
    }

    private fun blank(text: String, ranges: List<IntRange>): String {
        val out = StringBuilder(text)
        for (range in ranges) for (i in range) out.setCharAt(i, ' ')
        return out.toString()
    }

    /** More names than this fold a story away on the News tab. */
    private const val FEW = 3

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

    /** A regulator or court, or trouble: news wherever it stands. */
    private val TROUBLE = regex(
        "\\b(?:sebi|rbi|nclt|nclat|cbi|sfio|irdai|regulators?|courts?|tribunal)\\b", "(?-i:\\bED\\b)",
        "\\b(?:default\\w*|miss(?:es|ed)|delay\\w*|fail\\w*|frauds?|resign\\w*|quits?|steps? down|remov\\w+|oust\\w*|prob(?:es?|ed)|raid(?:s|ed)?|" +
            "arrest\\w*|accused|jailed|charged|reject\\w*|oppos\\w+|halt\\w*|auditors?)\\b",
    )

    /** Who a person is or was can be the news of an appointment. */
    private val OFFICE = regex("\\b(?:ceo|cfo|coo|md|chief|chair\\w*|president|founder|head|former|ex|minister|secretary|governor|judge|justice)\\b")

    private const val POST = "(?:company secretar(?:y|ies)|independent directors?|registrar)"
    private const val PERSON = "[A-Z][\\p{L}.'’]*(?:\\s+[A-Z][\\p{L}.'’]*){0,4}"

    /** "Appoints A. Rao and B. Sen as independent directors": the group is the names. */
    private val APPOINTED = Regex(
        "\\b(?i:(?:re-?)?appoint(?:s|ed|ment of)?|names|inducts|approves?)\\s+($PERSON(?:(?:,|\\s+and|\\s+&)\\s+$PERSON)*)\\s+(?i:as\\s+(?:(?:an?|its|the|new|additional)\\s+)*$POST)\\b",
    )

    /** "Beta Holdings confirms no encumbrance": a promoter the app does not know as a company. */
    private val DECLARANT = Regex("^($PERSON)\\s+(?i:(?:confirms|declares|discloses)\\s+no encumbrances?)\\b")

    private const val MONTH = "(?:jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)"

    private val DATE = regex(
        "\\bfy\\s?['’]?\\d{2}(?:\\d{2})?(?:-\\d{2,4})?\\b", "\\b\\d{1,2}(?:st|nd|rd|th)?\\s+$MONTH\\b", "\\b$MONTH\\.?\\s+\\d{1,2}(?:st|nd|rd|th)?\\b(?!\\s?%)",
        "\\b$MONTH\\b", "\\b\\d{1,3}(?:st|nd|rd|th)\\b", "\\b20\\d{2}(?:-\\d{2,4})?\\b(?!\\s?%)", "\\b\\d{1,2}(?:[:.]\\d{2})?\\s?(?:am|pm)\\b",
        "\\b\\d{1,2}[\\s-]years?\\b", "\\b(?:mon|tues|wednes|thurs|fri|satur|sun)day\\b",
    )

    /** The notices as they are worded. Words that could tell of something else are taken only inside a phrase. */
    private val NOTICE = regex(
        "\\b(?:annual|extra-?ordinary) general meeting\\b", "\\b[ae]gms?\\b", "\\bmeeting date\\b", "\\bresolutions? passed\\b", "\\bshare price\\b",
        "\\b(?:(?:closes|to close|closure of|shuts|reopens)\\s+)?trading window(?:\\s+(?:(?:to|will)\\s+)?(?:remains?\\s+)?(?:closed?|closure))?\\b",
        "\\b(?:ahead of|before|till|until|after|for|of|on)\\s+(?:(?:declaration of|the|unaudited|audited|q[1-4](?:\\s?fy\\s?\\d{2,4})?|quarterly|financial)\\s+)*results\\b(?=[^:;]*$)",
        "\\bnewspaper (?:ads?|advertisements?|publications?)\\b", "\\bin newspapers\\b", "\\bspecial window\\b",
        "\\b$POST\\b", "\\bcompliance officer\\b", "\\b(?:and|&) (?:share )?transfer agents?\\b",
        "\\bno encumbrances?\\b(?:\\s+(?:on|over)\\s+(?:(?:its|their|promoter)\\s+)?(?:shares|stake|holdings?|shareholding))?",
        "\\bre-?lodge?ment\\b(?:\\s+window)?(?:\\s+(?:of|for)\\s+(?:physical\\s+)?(?:shares|share transfers?|transfer (?:deeds|requests)))?",
        "\\bpostal ballot\\b", "\\be-voting\\b", "\\b(?:voting|vote) results?\\b", "\\bbrsr(?: report)?\\b", "\\bannual report\\b", "\\bdirector (?:re-?)?appointments?\\b",
        "(?:(?:₹|\\brs\\.?)\\s?[\\d,.]+\\s?(?:crore|cr)\\s+)?\\bcp redemption\\b(?:\\s+on due date)?", "\\bconfirms interest payment\\b(?:\\s+(?:on|for)\\s+(?:its\\s+)?(?:ncds?|(?:non-convertible )?debentures|bonds|commercial papers?))?",
    )

    private val GLUE: Set<String> = (
        "a an the and at by for from in of on to via with as its their s is are ahead both under this that " +
            "limited ltd company promoter promoters group shareholders members board " +
            "notice notices schedule schedules scheduled date time agenda location venue vc video conference conferencing virtual virtually " +
            "publishes published dispatches dispatched sends releases released files filed submits submitted intimates informs announces " +
            "sets fixes convenes calls hold holds holding confirms confirmed declares discloses certifies who nse bse approve approves approved approval seek seeks " +
            "appoint appoints appointed appointment appointments re reappoints reappointed reappointment names inducts " +
            "one two three four five new additional first second third term terms tenure year years consecutive today tomorrow week"
        ).split(" ").toSet()

    private const val FIGURE_SIGNS = "%₹$€£"
    private val WORD = Regex("\\p{L}+")

    /** Words of a headline that only gathers the companies it names. */
    private val LIST = regex(
        "\\bstocks?\\b", "\\bamong\\b", "(?:\\band|&)\\s+(?:\\d+\\s+)?(?:more|others?)\\b", "\\bvs\\b", "\\btop (?:\\d+ )?(?:picks|bets|gainers|losers)\\b", "\\b(?:gainers|losers)\\b",
        "\\bbuy,? sell\\b", "\\b(?:sensex|nifty|markets?)\\b", "\\b(?:record|ex)[\\s-](?:dates?|dividend)\\b", "\\bin focus\\b", "\\btargets?\\b", "\\bpicks\\b",
        "\\b(?:q[1-4]|quarterly|earnings)\\b.{0,30}\\b(?:today|tomorrow|this week|next week|preview|calendar)\\b", "\\bto (?:announce|declare|report|post) (?:\\w+ ){0,2}(?:results|earnings)\\b",
        "\\bshareholding\\b", "\\bportfolio\\b",
    )

    /** What a regulator, a court or a mishap does to each company named, however many there are. */
    private val ACTED_ON = regex(
        "\\b(?:fine[sd]?|penalt\\w+|penali[sz]\\w+|prob(?:es?|ed|ing)|raid(?:s|ed)?|investigat\\w+|show[\\s-]cause|notices? to|summon\\w*|ban(?:s|ned)?|bars|barred|" +
            "search(?:es|ed)|surveys?|hit by|downgrade[sd]?|strikes?|lawsuit|sues|sued|tax demand|merg(?:es?|ed|er)|" +
            "arrest(?:s|ed)?|charge[\\s-]?sheet(?:s|ed)?|frauds?|scams?|(?:cbi|ed|police|sfio) (?:books|booked|charges|charged))\\b",
    )
}
