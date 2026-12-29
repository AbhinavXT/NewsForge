package com.abhinavxt.newsforge.core.tag

import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.news.Happening

/**
 * What kind of story a headline is. Intake, the News tab and the morning brief all ask here, so a stored
 * kind reads the same wherever it is shown. A summary mentions results and orders in passing, so it is not
 * read, and a feed's own kind counts only when the headline has that sort of happening. A filing is not
 * read here: the exchange says what it is.
 */
object HeadlineKind {

    /**
     * @param feedHint the kind of the feed that carried the story, or the kind already stored for it.
     * @param namesCompany whether the headline names a listed company.
     */
    fun of(title: String, feedHint: Category?, namesCompany: Boolean): Category {
        // A subsidiary is not a subsidy, but it is still a company that money goes into.
        val text = title.replace(SUBSIDIARY, "arm")
        val ruled = ofRules(text, namesCompany)
        // "RBI fines a bank" is neither the central bank's policy nor a payout.
        if (ruled != Category.RESULTS && FINED.containsMatchIn(text)) return Category.REGULATORY
        if (ruled in DECISIVE) return ruled
        NEW_WORDINGS.firstOrNull { it.second.containsMatchIn(text) }?.let { return it.first }
        if (ruled != Category.OTHER) return ruled
        LAST_RESORT.firstOrNull { it.second.containsMatchIn(text) }?.let { return it.first }
        if (namesCompany && COURT.containsMatchIn(text)) return Category.REGULATORY
        return feedHint?.takeIf { supports(text, it, namesCompany) } ?: Category.OTHER
    }

    /** The first of [Categorizer.RULES], with the wordings added here, that the headline bears out. */
    private fun ofRules(text: String, namesCompany: Boolean): Category {
        val taxNotice = TAX_NOTICE.containsMatchIn(text)
        for (rule in Categorizer.RULES) {
            val kind = rule.category
            val matches = rule.pattern.containsMatchIn(text) || MORE_DECISIVE[kind]?.containsMatchIn(text) == true
            // A tax notice to a company is not tax policy.
            if (matches && !(kind == Category.POLICY && taxNotice) && bearsOut(text, kind, namesCompany)) return kind
        }
        return Category.OTHER
    }

    private fun supports(text: String, hint: Category, namesCompany: Boolean): Boolean = when (hint) {
        Category.RESULTS -> RESULT_WORD.containsMatchIn(text)
        // News of the economy or the world is not of one company.
        in WIDE -> !namesCompany
        else -> Happening.of(text)?.let { hint in kindsOf(it) } == true && bearsOut(text, hint, namesCompany)
    }

    /** A bare "order", "stake" or "bonus" makes no kind: it takes the words that say what was done. */
    private fun bearsOut(text: String, kind: Category, namesCompany: Boolean): Boolean = when (kind) {
        Category.ORDER_WIN -> ORDER_WON.containsMatchIn(text) && !LEGAL_ORDER.containsMatchIn(text)
        Category.MERGER, Category.BLOCK_DEAL -> !STAKE.containsMatchIn(text) || DEALT.containsMatchIn(text)
        Category.DIVIDEND, Category.FUNDRAISE -> !BONUS.containsMatchIn(text) || PAID_OUT.containsMatchIn(text)
        // Beside a company, a metal is as likely part of its name: "Vedanta Aluminium".
        Category.COMMODITY -> !namesCompany || !METAL.containsMatchIn(text) || COMMODITY_TRADE.containsMatchIn(text)
        else -> true
    }

    private fun kindsOf(happening: Happening): Set<Category> = when (happening) {
        Happening.RATING -> setOf(Category.RATING)
        Happening.PENALTY -> setOf(Category.REGULATORY)
        Happening.RESIGNATION, Happening.APPOINTMENT -> setOf(Category.MANAGEMENT)
        Happening.ORDER -> setOf(Category.ORDER_WIN)
        Happening.STAKE -> setOf(Category.MERGER, Category.BLOCK_DEAL)
        Happening.IPO, Happening.FUNDS -> setOf(Category.FUNDRAISE)
        Happening.PAYOUT -> setOf(Category.DIVIDEND, Category.FUNDRAISE)
        else -> emptySet()
    }

    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    /** These kinds, once the rules find them, are not overruled by another wording in the headline. */
    private val DECISIVE = setOf(Category.REGULATORY, Category.RESULTS, Category.PRICE_TARGET)
    private val WIDE = setOf(Category.POLICY, Category.MACRO, Category.GLOBAL, Category.GEOPOLITICS, Category.COMMODITY)

    private val MORE_DECISIVE: Map<Category, Regex> = mapOf(
        Category.RESULTS to regex("\\bq[1-4]\\s?fy\\s?\\d{2}"),
        Category.PRICE_TARGET to regex(
            "\\bsets?\\s+(?:a\\s+)?(?:new\\s+)?(?:rs\\.?|₹)\\s?[\\d,]+\\s+(?:price\\s+)?target\\b|" +
                "\\b(?:buy|sell|hold|accumulate)\\b.{0,60}?\\btarget of (?:rs\\.?|₹)|" +
                "['‘\"](?:buy|sell|hold)['’\"] (?:call|rating)\\b|\\binitiates? ['‘\"]?(?:buy|sell|neutral|outperform|accumulate)\\b",
        ),
    )

    private const val OFFICER = "(?:ceo|cfo|cto|coo|md|chairman|chairperson|director|head|chief(?!\\s+(?:minister|justice)))s?"
    private const val INSIDER = "(?:promoters?|chairman|chairperson|ceo|cfo|md|wtd|director)"

    /** A few words of one clause: punctuation, or a change of who is speaking, ends it. */
    private const val SAME_CLAUSE = "(?:\\s+(?!(?:says?|said|as|after|while)\\b)[\\w&.'’-]+){0,9}?\\s+"

    private const val SUM = "(?:rs\\.?|inr|₹|\\$|usd|aed)\\s?[\\d,.]+(?:[\\s-]*(?:crore|cr|lakh|million|billion|mn|bn)\\b)?"

    /** Money put here is spent on the business itself, not on buying into a company. */
    private const val CAPITAL_SPENDING = "(?:plant|facility|unit|factory|project|expansion|capex|capacity|refinery|park|cent(?:re|er)|india)"

    /** What an investment can be in: a company, not a place or a thing to be built. */
    private const val A_COMPANY = "(?:arm|compan(?:y|ies)|firm|startup|joint venture|['’]s (?:[\\w-]+ ){0,2}?business|" +
        "(?-i:[A-Z]\\w+ (?:Services|Limited|Ltd)))"

    private const val AUTHORITY = "(?:pollution|control board|committee|authority|regulator|court|tribunal|government|govt|collector|(?-i:NGT|PCB))"
    private const val WORKS = "(?:plant|unit|factory|facility|mill|smelter|refinery)"

    private val NEW_WORDINGS: List<Pair<Category, Regex>> = listOf(
        Category.REGULATORY to regex(
            "\\b$WORKS\\b[^.:;|]{0,30}?\\b(?:shut(?: down)?|sealed|closed)\\b[^.:;|]{0,20}?\\b(?:by|on (?:the )?orders? of)\\b[^.:;|]{0,40}?\\b$AUTHORITY\\b|" +
                "\\b$AUTHORITY\\b.{0,30}?\\b(?:orders?|ordered|directs?|directed)\\b.{0,20}?\\b(?:closure|sealing|shutdown) of\\b|" +
                "\\bclosure (?:order|notice)\\b|" +
                "\\b(?:cancel\\w*|suspend\\w*|revok\\w+)\\b[^.:;|]{0,40}?\\b(?:licen[cs]es?|registrations?)\\b(?! (?:agreement|deal|pact|fee))|" +
                "\\b(?:licen[cs]e|registration)s?\\b[^.:;|]{0,30}?\\b(?:cancelled|canceled|suspended|revoked)\\b",
        ),
        Category.MANAGEMENT to regex(
            "\\b$OFFICER\\b$SAME_CLAUSE(?:quits?|resigns?|exits?|steps? down|stepped down)\\b|" +
                "\\b(?:ceo|cfo|cto|coo|md|chairman)(?:['’]s)? exit\\b|(?<![:,] )\\binterim (?:ceo|cfo|cto|coo|md|chairman|chief)\\b|\\bresign from\\b.{0,40}?\\bboard\\b",
        ),
        Category.FUNDRAISE to regex(
            "\\bbuy[\\s-]?back\\b(?!.*\\bdividend)(?<!dividend.{0,80})|" +
                "\\b(?:issu\\w+|allot\\w*|convertible|preferential|rais\\w+)\\b.{0,40}?\\bwarrants\\b|\\bwarrants? (?:issue|allotment|conversion)\\b|\\bconver\\w+\\b.{0,40}?\\bwarrants\\b|" +
                "\\b(?:secures?|secured|raises?|raised|mops up|garners?)\\s+(?:over |up to |about )?(?:rs\\.?|₹|\\$|usd)\\s?[\\d,.]+.{0,40}?\\b(?:funds?|funding|loan|debt|bonds?)\\b|" +
                "\\ballot\\w*\\b.{0,40}?\\bncds\\b|\\bdraft (?:ipo )?papers\\b|\\bdrhp\\b|" +
                "\\b(?:nod|approv\\w+|issu\\w+|rais\\w+)\\b.{0,40}?\\bfccbs?\\b|" +
                "\\b(?:market|stock market|bourse|premium) debut\\b|\\bdebut on (?:the )?(?:nse|bse)\\b|\\bshares? (?:(?:list|lists|listed) at|debuts?)\\b",
        ),
        Category.BLOCK_DEAL to regex(
            "\\b$INSIDER\\b$SAME_CLAUSE(?:buys?|bought|sells?|sold|sell|acquires?|offloads?|transfers?)\\b.{0,30}?\\b(?:shares|stake)\\b|" +
                "\\bpromoters?\\b$SAME_CLAUSE(?:rais(?:es|ed|ing)|hik(?:es|ed|ing)|increas(?:es|ed|ing))\\s+(?:\\w+\\s+){0,2}?stake\\b|" +
                "\\bstake (?:rises|falls|drops|increases) to\\b|\\bpromoters?['’]? (?:share ?)?(?:holding|stake) (?:rises|falls|drops|increases|reaches)\\b|\\bpromoter share transfer\\b|\\binter[\\s-]se\\b|\\bblock trade\\b|\\bencumbrance\\b|" +
                "\\bpledge[sd]?\\b.{0,30}?\\bshares\\b|\\bshares? pledged?\\b|\\bnon[\\s-]disposal undertaking\\b|" +
                "\\bgains? (?:a )?(?:direct )?[\\d.]+% (?:[\\w-]+ ){0,4}?stake\\b",
        ),
        Category.MERGER to regex(
            "\\b(?:rais(?:e|es|ed|ing)|hik(?:e|es|ed|ing)|increas(?:e|es|ed|ing)|lift(?:s|ed|ing)?)\\s+(?:\\w+\\s+){0,2}?stake\\b|" +
                "\\bcontrol bid\\b|\\bfull control of\\b|\\bshare swap\\b|\\bamalgamat\\w+|\\bstake and changes? control\\b|\\bchange (?:of|in) control\\b(?! room)|" +
                // A joint venture formed or paid into; one that wins an order is not news of the venture.
                "\\b(?:forms?|formed|forming|signs?(?! off\\b)|signed(?! off\\b)|inks?|inked|enters?|entered|invests?|infuses?|infused)\\b.{0,50}?\\b(?:joint venture|(?-i:JVA?))\\b|" +
                "\\b(?:joint venture|(?-i:JV)) (?:deal|agreement)\\b|" +
                "\\binvest(?:s|ed|ing)?\\s+(?:(?:over|up to|about)\\s+)?$SUM\\s+(?:in|into)\\b" +
                "(?![^.:;|]{0,60}?\\b$CAPITAL_SPENDING\\b)[^.:;|]{0,60}?\\b$A_COMPANY\\b|" +
                "\\binvestments? in (?:\\d+|two|three|four|five|six|seven) companies\\b|\\binvestment in (?-i:[A-Z][a-z]+[A-Z])|" +
                "\\binvestment in (?:its )?(?:[\\w-]+ ){0,3}?arm\\b|" +
                "\\b(?:to sell|sells|sale of)\\b[^.:;|]{0,80}?\\b(?:undertaking|assets|business)\\b[^;|]{0,60}?\\bfor (?:rs\\.?|₹|\\$|usd)\\s?\\d",
        ),
        Category.ORDER_WIN to regex("\\blowest bidder\\b|\\bto supply\\b.{0,80}?\\b(?:crore|cr|million)\\s+(?:order|contract)\\b|\\b(?:crore|cr|million)\\s+order\\b[^.:;]{0,20}:[^.:;]{0,40}?\\bbags\\b|" +
            "\\b(?:bags?|bagged|bagging|wins?|won|secur(?:es?|ed|ing))\\b.{0,40}?\\b(?:crore|cr|million)[\\s-]+(?:(?!(?:tax|gst|demand|court)\\b)[\\w-]+\\s+){0,2}?(?:order|contract)\\b"),
        Category.GLOBAL to regex("\\b(?:nikkei|hang seng|kospi|topix|ftse|dax)\\b|\\b(?:us|asian|european) (?:stocks?|shares)\\b"),
        Category.COMMODITY to regex(
            "\\boil prices?\\b|(?:^|\\bmcx )(?:oil|gold|silver)(?:,? (?:and )?silver)? (?:rises?|falls?|slips?|climbs?|surges?|advances?|steadies)\\b",
        ),
    )

    private val TAX_NOTICE = regex("\\b(?:tax|gst|customs|penalty)\\s+(?:demand|notice|show[\\s-]cause)\\b|\\b(?:demand|show[\\s-]cause) notice\\b")

    /** Read only when nothing else fits. */
    private val LAST_RESORT: List<Pair<Category, Regex>> = listOf(
        Category.REGULATORY to regex("${TAX_NOTICE.pattern}|\\btax order with (?:a )?demand\\b|\\b(?-i:ED) (?:attaches|raids|arrests|searches)\\b|" +
            "\\bpays? (?:a )?(?:(?:rs\\.?|₹)\\s?[\\d,.]+ (?:(?:lakh|crore) )?)?fine (?:to|for|of|over)\\b"),
        Category.ORDER_WIN to regex("\\bconsortium\\b.{0,60}?\\b(?:selected|to build|wins?|bags?)\\b|\\bwinning consortium\\b"),
    )

    /** A court matters to a holder only when the headline says whose case it is. */
    private val COURT = regex("\\b(?:high court|supreme court|nclat|itat|tribunal|injunction|arbitra(?:l|tion) award)\\b|\\b(?-i:HC|SAT)\\b")

    private val SUBSIDIARY = regex("\\bsubsidiar(?:y|ies)\\b")
    private val RESULT_WORD = regex("\\bresults?\\b")
    private val METAL = regex("\\b(?:aluminium|copper)\\b")
    private val COMMODITY_TRADE = regex("\\b(?:prices?|crude|brent|wti|opec|lme|mcx|futures|commodit\\w+)\\b")

    private val FINED = regex("\\b(?:fined|(?:rbi|sebi|cci|irdai|regulator)\\b.{0,30}?\\b(?:fines|penali[sz]es|(?:imposes|slaps)\\b.{0,40}\\bpenalty))\\b")
    private val ORDER_WON = regex(
        "\\b(?:bag(?:s|ged|ging)?|w[io]ns?|secur\\w+|receiv\\w+|award\\w*|clinch\\w*|land(?:s|ed)?|gets?|got)\\b.{0,60}?\\b(?:orders?|contracts?|tender|bid)\\b|" +
            "\\b(?:orders?|contracts?)\\b.{0,30}?\\b(?:from|to supply|placed (?:on|with)|awarded to)\\b|\\b(?:order|contract) worth\\b|" +
            "\\b(?:crore|cr|million)\\s+order\\b[^.:;]{0,20}:[^.:;]{0,40}?\\bbags\\b|\\border book\\b|\\bwork order\\b|\\bletter of intent\\b|\\bloi\\b|\\bl1\\b|\\blowest bidder\\b",
    )
    private val LEGAL_ORDER = regex("\\b(?:tax|gst|demand|penalty|court|tribunal|assessment|customs|attachment|interim|stay)\\s+order\\b")
    private val STAKE = regex("\\bstakes?\\b")
    private val DEALT = regex(
        "\\b(?:buy\\w*|bought|acqui\\w+|sell\\w*|sold|sale|offload\\w*|divest\\w*|pick\\w*|purchas\\w+|rais\\w+|hik\\w+|increas\\w+|cuts?|trim\\w*|par(?:es|ed|ing)|" +
            "takes?|took|merg\\w+|takeover|buyout)\\b",
    )
    private val BONUS = regex("\\bbonus\\b")
    private val PAID_OUT = regex("\\bbonus (?:issue|shares?)\\b|\\b\\d+:\\d+ bonus\\b|\\bdividend\\b|\\bbuy[\\s-]?back\\b")
}
