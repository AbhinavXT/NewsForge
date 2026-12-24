package com.abhinavxt.newsforge.core.links

import com.abhinavxt.newsforge.core.learn.HeadlineNumbers
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.EarningsHistory
import com.abhinavxt.newsforge.core.quote.ResultsStory
import com.abhinavxt.newsforge.core.research.CompanySize
import com.abhinavxt.newsforge.core.research.FilingImpact
import kotlin.math.abs

enum class DealKind(val label: String, val category: Category) {
    ORDER("Order won", Category.ORDER_WIN),
    PURCHASE("Order given", Category.ORDER_WIN),
    SALE("Sold a stake or unit", Category.MERGER),
    ACQUISITION("Bought", Category.MERGER),
    PARTNERSHIP("Partnership", Category.MERGER),
}

/** A filing or a headline, before anyone has decided it is a deal. */
data class DealSource(
    val atMillis: Long,
    val text: String,
    val link: String?,
    val official: Boolean,
    /** The filing's attached document, when it has been read. */
    val document: String? = null,
)

/** The stock's move over the first session that could react, and over five; [day] and [week] have the Nifty's taken out. */
data class PriceEffect(val day: Double?, val week: Double?, val rawDay: Double?) {
    companion object {
        fun of(atMillis: Long, bars: List<Candle>, nifty: List<Candle>): PriceEffect {
            val story = listOf(ResultsStory(atMillis, "", ""))
            val own = EarningsHistory.of(story, bars).first()
            val market = EarningsHistory.of(story, nifty).first()
            fun less(a: Double?, b: Double?) = if (a == null || b == null) null else a - b
            return PriceEffect(
                less(own.dayMovePercent, market.dayMovePercent),
                less(own.weekMovePercent, market.weekMovePercent),
                own.dayMovePercent,
            )
        }
    }
}

data class Deal(
    val atMillis: Long,
    val kind: DealKind,
    val title: String,
    val partners: List<String>,
    val crore: Double?,
    val link: String?,
    /** The company told the exchange, rather than only a newspaper saying so. */
    val official: Boolean,
    val effect: PriceEffect? = null,
    val impact: FilingImpact? = null,
)

/** Reads who a company dealt with, for how much, out of filings and headlines. */
object Deals {

    private const val SAME_DEAL_MS = 4L * 24 * 60 * 60 * 1000

    private fun rx(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    /** Orders of the other kind, takeover-code paperwork, and stories about deals rather than of them. */
    private val NOT_A_DEAL = rx(
        "orders? passed|\\bgst\\b|\\btax\\b|\\bcourt\\b|tribunal|\\bnclt\\b|penalt|demand order|rumour|clarification|" +
            "regulation (10|29|31)|\\bsast\\b|incorporat|esop|trading window|newspaper|" +
            "net profit|\\bq[1-4]\\b|results|target price|price target|stocks? to (watch|buy)|\\bmay\\b|\\blikely\\b|" +
            "\\beyes\\b|\\bexpects?\\b|in talks|\\bplans? to\\b|mutual fund|promoter|\\blic\\b|\\bhc\\b|\\badvis|legal advis|\\bacts (on|as)\\b|\\bbuzz\\b|on report|outlook|mangaldas|khaitan|block deal|bulk deal|brokerage|\\beditions?\\b",
    )

    private val PATTERNS = listOf(
        DealKind.ORDER to rx(
            "bagging/receiving of orders|letter of (award|intent)|orders? worth|contract worth|" +
                "\\b(bags?|wins?|won|secures?|secured|securing|receives?|received|awarded|clinch\\w*|gets?|lands?)\\b.{0,80}\\b(orders?|contracts?|projects?|deals?)\\b",
        ),
        DealKind.SALE to rx("\\b(sells?|sold|divests?|offloads?|exits?)\\b.{0,60}\\b(stake|unit|business|subsidiary|arm)\\b|slump sale|sale or disposal|divestment"),
        DealKind.ACQUISITION to rx("\\bacqui(re|res|red|ring|sition)\\b|takes? over|\\bbuys?\\b.{0,60}\\bstake\\b|picks? up.{0,40}\\bstake\\b"),
        DealKind.PARTNERSHIP to rx(
            "joint venture|\\bjv\\b|\\bmou\\b|memorandum of understanding|partners? (with|to)\\b|partnership|\\btie[- ]?up|ties up|" +
                "teams? up|collaborat|strategic alliance|joins? hands|\\bagreements?\\b|\\bsigns?\\b.{0,60}\\b(pact|deal|contract)\\b",
        ),
    )

    fun kindOf(text: String): DealKind? {
        if (NOT_A_DEAL.containsMatchIn(text)) return null
        return PATTERNS.firstOrNull { it.second.containsMatchIn(text) }?.first
    }

    private val FOREIGN = rx("(\\$|\\busd|€|\\beur\\b|£)\\s*\\d")

    /** The first rupee amount: later ones are usually the year's running total. */
    fun croreOf(text: String): Double? =
        if (FOREIGN.containsMatchIn(text)) null else HeadlineNumbers.firstCroreIn(text.replace(BACKLOG, ""))?.takeIf { it > 0 && it < BIGGEST_CRORE }

    /** What the company already had, or is worth, rather than what it just won. */
    private val BACKLOG = rx("[\\d.,]+\\s*(?:lakh\\s+)?(?:crore|cr)\\s+(?:order ?book|m-?cap|market cap)")

    /** Above this the figure is a whole project, a market or a market value, not one company's deal. */
    private const val BIGGEST_CRORE = 100_000.0

    private val SENTENCE = Regex("(?<!\\b(?:Rs|No|Nos|Ltd|Pvt|Mr|Ms|Dr|M/s|viz|i\\.e))[.;:]\\s+(?=[A-Z0-9“\"₹•])")
    private val RUPEES = rx("(?:₹|\\brs\\.?|\\binr|\\brupees)\\s*~?\\s*\\d")
    private val PLAIN_RUPEES = rx("(?:₹|\\brs\\.?|\\binr)\\s*(\\d[\\d,]{8,})(?:/-|\\b)")
    private val PRICED = rx("\\borders?\\b|\\bcontracts?\\b|consideration|\\bworth\\b|cost of acquisition|aggregating")

    /** Running totals, guidance and company size, which sit beside the deal in every press release. */
    private val NOT_THE_PRICE = rx("till date|to date|cumulative|guidance|order book|order inflow|revenue|turnover|net ?worth|\\blast year\\b|since inception")
    private val DISPUTE = rx("demand(?:ed|ing)? .{0,40}(?:tax|penalt|interest)|appellate|tribunal|show cause|penalty of|assessment order")
    private val NAMED = rx(
        "name(?:\\(s\\))? of (?:the )?(?:entity|entities|customer|client|target(?: entity| company)?|part(?:y|ies))" +
            "(?: (?:awarding|to whom|with whom|issuing)[^,:;]{0,60})?[,:;)]*\\s+",
    )

    /** The `("SAFHAL")` after a company's name, but not the "(India)" inside one. */
    private val SHORT_FORM = Regex("\\s*\\((?!India|I\\))[^)]{1,60}\\)")

    private fun sentences(document: String) = document.replace(Regex("\\s+"), " ").split(SENTENCE)

    /** A tax or court "order", which the exchange files under the same word. */
    fun isDispute(document: String): Boolean = DISPUTE.containsMatchIn(document)

    /** The price in a filing's document: the first rupee amount said of the deal itself. */
    fun croreInDocument(document: String): Double? = sentences(document).firstNotNullOfOrNull { line ->
        if (!PRICED.containsMatchIn(line) || NOT_THE_PRICE.containsMatchIn(line)) return@firstNotNullOfOrNull null
        val written = if (RUPEES.containsMatchIn(line)) croreOf(line.replace(Regex("\\$|(?i)\\busd"), "")) else null
        written ?: PLAIN_RUPEES.find(line)?.groupValues?.get(1)?.replace(",", "")?.toDoubleOrNull()?.div(1e7)?.takeIf { it < BIGGEST_CRORE }
    }

    /** The other side, from the exchange's disclosure form or the first lines that speak of the deal. */
    fun partnersInDocument(document: String, isSelf: (String) -> Boolean): List<String> {
        val flat = document.replace(Regex("\\s+"), " ")
        val named = NAMED.findAll(flat).mapNotNull { name(flat.substring(it.range.last + 1).replaceFirst(SHORT_FORM, ",")) }.map(::tidy).filter { usable(it, isSelf) }.toList()
        if (named.isNotEmpty()) return named.distinctBy { it.lowercase() }.take(2)
        return sentences(document).filter { PATTERNS.any { p -> p.second.containsMatchIn(it) } }.take(4)
            .firstNotNullOfOrNull { line ->
                // The other side is named again and again; a stray capitalised phrase only once.
                partnersIn(line, isSelf).filter { flat.split(it, ignoreCase = true).size > 2 }.take(2).takeIf { it.isNotEmpty() }
            }.orEmpty()
    }

    private fun usable(name: String, isSelf: (String) -> Boolean) =
        name.length >= 3 && name.lowercase() !in NOISE && !name.startsWith("AI-") && !OFFICIALDOM.containsMatchIn(name) && !isSelf(name)

    /** Who a filing is addressed to, and the rules it cites. */
    private val OFFICIALDOM = rx("stock exchange|securities and|\\bsebi\\b|regulation|disclosure|\\bboard\\b|schedule|listing|corporate relation|not applicable|digitally|\\blab\\b|\\bassembly\\b|\\bdate\\b|\\blakhs?\\b|\\bcrores?\\b|rupees|authority|^(?:part|significant|particulars|details?|description)\\b|\\bcompany\\b.{0,3}$|\\bindia\\b.{0,2}$|^(?:mr|ms|dr|shri|smt)\\b")

    /** Buyers that headlines name without a "from" in front. */
    private val KNOWN_BUYERS = Regex(
        "Indian (?:Navy|Army|Air Force|Coast Guard|Railways?)|(?:Defence Ministry|Ministry of Defen[cs]e)|" +
            "\\b(?:NHAI|SECI|DRDO|ISRO|NTPC|NHPC|PGCIL|MoD|SJVN|RVNL|BSNL|ONGC|HAL|DMRC|NPCIL)\\b",
    )

    private val TRIGGER = rx(
        "\\b(?:from|with|between|stake in|acquires?|acquired|acquisition of|buys?|partners?|signed by|awarded by)\\s+(?:the\\s+|m/s\\.?\\s+)?",
    )
    private val COPULA = Regex("\\band ([A-Z][\\w&.' -]{2,50}?) (?:[Ss]igns?|[Pp]artner|[Tt]eam|[Jj]oin|[Ii]nk|[Cc]ollaborate|[Tt]ie)\\b")

    /** Words that end a name, including in headlines that capitalise everything. */
    private val STOPS = setOf(
        "for", "to", "in", "on", "at", "as", "after", "worth", "share", "shares", "stock", "stocks", "rs", "from", "with", "by", "crore", "cr",
        "order", "orders", "contract", "contracts", "since", "its", "via", "new", "amid", "over", "stake", "majority", "minority", "full", "ownership", "remaining",
        "additional", "is", "are", "was", "has", "have", "had", "will", "up", "down", "key", "check", "that", "this", "which", "through", "under", "during", "dated",
        "signs", "sign", "inks", "deal", "receives", "receive", "secures", "secure", "bags", "bag", "wins", "win", "gets", "lands", "arm", "price", "jv", "forge", "announce", "announces", "extend", "extends", "launch", "deepen", "strengthen", "partner", "partners", "team", "join", "collaborate", "project", "projects", "regarding", "pursuant", "of", "the", "a", "an", "multiple", "various", "two", "three", "four", "one", "global", "domestic",
    )
    private val NOISE = setOf(
        "india", "nse", "bse", "exchange", "board", "company", "sebi", "us", "uk", "usa", "europe", "middle east", "africa", "south america", "north america", "asia",
        "australia", "saudi arabia", "uae", "government", "govt", "centre", "maharashtra", "gujarat", "karnataka", "rajasthan", "tamil nadu", "odisha", "international",
        "january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december",
        "jan", "feb", "mar", "apr", "jun", "jul", "aug", "sep", "oct", "nov", "dec", "ai", "norway", "german", "belgian", "japanese", "american", "innovation", "ltd", "limited", "co", "fy26", "fy27", "fy28", "overseas", "clients", "customers",
        "smallcap", "small-cap", "midcap", "mid-cap", "largecap", "large-cap", "microcap", "multibagger", "penny", "psu", "defence",
    )
    private val OWNED = Regex("^([A-Z]\\w{2,})-(?:owned|arm|led|backed|based)$")
    private val LEGAL = rx("[ ,]+(ltd|limited|pvt|private|inc|llc|plc|corp|co|gmbh|ag|sa)\\.?$")

    /** The other side of the deal. [isSelf] says whether a name is the company the story is about. */
    fun partnersIn(text: String, isSelf: (String) -> Boolean): List<String> {
        val found = ArrayList<String>()
        KNOWN_BUYERS.findAll(text).forEach { found += it.value }
        COPULA.find(text)?.let { found += it.groupValues[1] }
        for (match in TRIGGER.findAll(text)) {
            val rest = text.substring(match.range.last + 1)
            if (match.value.startsWith("between", ignoreCase = true)) {
                rest.split(Regex(",\\s+|\\s+and\\s+")).forEach { part -> name(part)?.let { found += it } }
            } else {
                name(rest)?.let { found += it }
            }
        }
        val names = found.map(::tidy).map { if (it.equals("Ministry of Defence", true) || it.equals("Ministry of Defense", true) || it == "MoD") "Defence Ministry" else it }.filter { usable(it, isSelf) }
            .distinctBy { it.lowercase() }
        // "Navy" inside "Indian Navy" is one buyer, not two.
        return names.filter { n -> names.none { it.length > n.length && it.contains(n, ignoreCase = true) } }.take(4)
    }

    /** The run of capitalised words [text] opens with. */
    private fun name(text: String): String? {
        val words = ArrayList<String>()
        for (raw in text.split(Regex("\\s+"))) {
            val word = raw.trim('"', '\'', '“', '”', '‘', '’', '(', ')')
            val bare = word.trimEnd(',', ';', ':', '.', '?', '!', '"', '\'', '”', '’', ')').removeSuffix("'s").removeSuffix("’s")
            // "Porsche-owned MHP": the name is what comes before the hyphen.
            OWNED.find(bare)?.let { words += it.groupValues[1]; return words.joinToString(" ") }
            val joins = words.isNotEmpty() && (bare == "of" || bare == "and" || bare == "&")
            if (!joins && (bare.isEmpty() || !bare[0].isUpperCase() || bare.lowercase() in STOPS)) break
            words += bare
            if (words.size == 7 || (word != bare && !bare.equals("Ltd", true) && !bare.equals("Co", true))) break
        }
        while (words.isNotEmpty() && words.last().lowercase() in setOf("of", "and", "&")) words.removeAt(words.lastIndex)
        return words.joinToString(" ").takeIf { it.isNotEmpty() }
    }

    private fun tidy(name: String): String {
        var out = name.trim()
        while (true) {
            val next = out.replace(LEGAL, "").trim(' ', ',', '.')
            if (next == out) return out
            out = next
        }
    }

    /**
     * One entry per deal, newest first: a filing gives the hour, a headline the amount and the
     * name, and several papers report the same one.
     */
    fun collect(sources: List<DealSource>, selfNames: List<String>, isSelf: (String) -> Boolean): List<Deal> {
        val self = selfNames.joinToString("|", "(?:", ")", transform = Regex::escape)
        val fromSelf = rx("\\b(?:from|by)\\s+(?:the\\s+)?$self\\b|\\b$self\\b(?:['’]s)?.{0,25}\\border\\b")
        // "BEL and X sign", or "X and BEL sign": the other name beside the company's own.
        val besideSelf = rx("^(.{3,60}?)(?:,| and| &)\\s+$self\\b|\\b$self(?: limited| ltd)?(?:,| and| &)\\s+(.+)")
        fun beside(text: String): List<String> = besideSelf.find(text)?.groupValues?.drop(1)?.filter { it.isNotEmpty() }.orEmpty()
            .mapNotNull(::name).map(::tidy).filter { it.length >= 3 && it.lowercase() !in NOISE && !isSelf(it) }
        val opensWithSelf = rx("^(?:\\W*[\\w'’&]+\\W+){0,2}$self\\b")
        val deals = ArrayList<Deal>()
        for (source in sources.sortedBy { it.atMillis }) {
            val kind = kindOf(source.text) ?: continue
            if (source.document != null && kind == DealKind.ORDER && isDispute(source.document)) continue
            // "Avantel bags order from BEL" is BEL buying, and names one of its suppliers.
            val given = kind == DealKind.ORDER && !source.official && !opensWithSelf.containsMatchIn(source.text) && fromSelf.containsMatchIn(source.text)
            val partners = if (given) listOfNotNull(name(source.text)?.let(::tidy)?.takeIf { it.length >= 3 && it.lowercase() !in NOISE && !isSelf(it) }) else {
                partnersIn(source.text, isSelf).ifEmpty { if (kind == DealKind.PARTNERSHIP) beside(source.text) else emptyList() }
                    .ifEmpty { source.document?.let { partnersInDocument(it, isSelf) }.orEmpty() }
            }
            val next = Deal(source.atMillis, if (given) DealKind.PURCHASE else kind, source.text, partners, croreOf(source.text) ?: source.document?.let(::croreInDocument), source.link, source.official)
            val index = deals.indices
                .filter { same(deals[it], next) }
                .minByOrNull { next.atMillis - deals[it].atMillis }
            if (index == null) deals += next else deals[index] = merge(deals[index], next)
        }
        return deals.sortedByDescending { it.atMillis }
    }

    private fun same(a: Deal, b: Deal): Boolean {
        if (abs(b.atMillis - a.atMillis) > SAME_DEAL_MS) return false
        val x = a.crore
        val y = b.crore
        // One paper's "order" is another's "contract signed"; the amount says they are one.
        if (a.kind != b.kind) return x != null && y != null && abs(x - y) <= 0.01 * maxOf(x, y)
        if (x != null && y != null) return abs(x - y) <= 0.05 * maxOf(x, y)
        // Two filings are two events, and two different names are two deals.
        if (a.official && b.official) return false
        return a.partners.isEmpty() || b.partners.isEmpty() || a.partners.any { p -> b.partners.any { it.equals(p, true) } }
    }

    private fun merge(a: Deal, b: Deal): Deal {
        fun detail(d: Deal) = (if (d.partners.isNotEmpty()) 2 else 0) + (if (d.crore != null) 1 else 0)
        val better = if (detail(b) > detail(a)) b else a
        return a.copy(
            title = better.title,
            link = better.link,
            partners = (a.partners + b.partners).distinctBy { it.lowercase() }.take(4),
            crore = a.crore ?: b.crore,
            official = a.official || b.official,
        )
    }

    fun measure(deal: Deal, bars: List<Candle>, nifty: List<Candle>, size: CompanySize?): Deal = deal.copy(
        effect = PriceEffect.of(deal.atMillis, bars, nifty),
        impact = deal.crore?.let { FilingImpact.of("$it crore", deal.kind.category, size) },
    )
}
