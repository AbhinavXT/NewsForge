package com.abhinavxt.newsforge.core.tag

import java.util.Locale

/**
 * One tradable name and every way a newsroom might refer to it.
 *
 * [aliases] should carry the short forms ("RIL"), the legal name without the suffix
 * ("Reliance Industries"), and the colloquial one ("Reliance"), because headlines use all
 * three interchangeably.
 */
data class SymbolEntry(
    val symbol: String,
    val name: String,
    val aliases: List<String> = emptyList(),
    /** [com.abhinavxt.newsforge.core.tag.Sector] name, or null when unclassified. */
    val sector: String? = null,
    /**
     * True for entries imported in bulk rather than written by hand.
     *
     * The distinction earns its keep at exactly one place in the phrase table: a
     * hand-written entry may claim a single common word, a bulk-imported one may not.
     * Two hundred curated names can be checked; two thousand imported ones cannot, and
     * among them sit Trent, Titan, Orient and Zen — every one of which is an ordinary
     * English word that appears in market copy meaning nothing of the sort.
     */
    val generated: Boolean = false,
)

/** One company mention: [start] inclusive, [end] exclusive, as character offsets. */
data class SymbolSpan(val start: Int, val end: Int, val symbol: String)

/**
 * Maps free text to NSE symbols by longest phrase match.
 *
 * A trie or Aho-Corasick would be asymptotically nicer, but the phrase table is a few
 * thousand entries and headlines are twenty tokens, so a windowed hash lookup is both
 * fast enough and far easier to reason about when a match goes wrong.
 */
class SymbolLexicon(entries: List<SymbolEntry>) {

    private val phrases: Map<String, String>
    private val maxPhraseTokens: Int

    /** The names of each company the bulk list added under its ticker, for [isPartOfAnotherName]. */
    private val bulkTickers: Map<String, List<List<String>>> by lazy { tickerNames() }

    private val names = ArrayList<CompanyNames.Name>()
    private val symbols: Set<String> = entries.mapTo(HashSet()) { it.symbol }
    private val shortNames: Map<String, Set<String>> by lazy {
        names.groupBy({ it.symbol }, { it.tokens[0] }).mapValues { (symbol, words) -> words.toSet() + symbol.lowercase(Locale.US) }
    }
    private val generatedSymbols = HashSet<String>()

    init {
        val table = HashMap<String, String>()
        var longest = 1
        for (entry in entries) {
            val candidates = buildList {
                add(entry.symbol)
                add(entry.name)
                addAll(entry.aliases)
            }
            for ((index, candidate) in candidates.withIndex()) {
                val tokens = tokenize(candidate)
                if (tokens.isEmpty()) continue
                // The first candidate is the ticker, which is no part of the name.
                if (index > 0) {
                    val named = if (tokens.last() == CORPORATE_FORM) tokens.dropLast(1) else tokens
                    // The bulk list's alias is its name without the suffix: once is enough.
                    val repeated = names.lastOrNull()?.let { it.symbol == entry.symbol && it.tokens == named } == true
                    if (named.isNotEmpty() && !repeated) names += CompanyNames.Name(entry.symbol, named)
                }
                val key = tokens.joinToString(" ")
                // Single short tokens ("IT", "GO") collide with ordinary English far too
                // often to be worth the coverage they add.
                if (tokens.size == 1 && key.length < 3) continue
                if (tokens.size == 1 && key in AMBIGUOUS) continue
                // A bulk-imported entry has to earn a single-token claim by being an
                // improbable word. "symbiotec" is nobody's prose; "trent" is a river, a
                // surname and a retailer, and only one of those is on the exchange.
                // Length is a crude proxy for improbability and is the only one available
                // without shipping an English dictionary — so it is set where the common
                // false positives fall, and multi-token names are unaffected.
                if (tokens.size == 1 && entry.generated && key.length < MIN_GENERATED_LENGTH) {
                    continue
                }
                // First writer wins, so an earlier (larger, more likely) company keeps a
                // shared alias instead of a later one silently stealing it.
                table.putIfAbsent(key, entry.symbol)
                if (tokens.size > longest) longest = tokens.size
            }
            if (entry.generated) generatedSymbols += entry.symbol
        }
        // Only where both halves are listed, so that a shared name is never invented.
        if (TataMotors.PASSENGER in symbols && TataMotors.COMMERCIAL in symbols) {
            for (name in TataMotors.SHARED_NAMES) table[tokenize(name).joinToString(" ")] = SHARED
        }
        table.putAll(CompanyNames.shortened(names, table))
        if ("BANKINDIA" in symbols) table.putIfAbsent("boi", "BANKINDIA")
        for (name in CompanyNames.NOBODYS) table.putIfAbsent(tokenize(name).joinToString(" "), NOBODY)
        table.putAll(CompanyNames.starts(names, table) { it in WordTickers.CAPITALS_ONLY })
        phrases = table
        // Every other phrase added here is the start of a longer one, or short.
        maxPhraseTokens = maxOf(longest, CompanyNames.NOBODYS.maxOf { tokenize(it).size })
    }

    /** By ticker, the names of each bulk company that could be refused for the word beside it. */
    private fun tickerNames(): Map<String, List<List<String>>> {
        val tickers = HashMap<String, MutableList<List<String>>>()
        for (symbol in generatedSymbols) tickers[symbol.lowercase(Locale.US)] = ArrayList()
        // A company whose whole name is its ticker is not refused for the word that stands beside it.
        for (name in names) if (name.tokens.size == 1) tickers.remove(name.tokens[0])
        for (name in names) tickers[name.symbol.lowercase(Locale.US)]?.add(name.tokens)
        return tickers
    }

    /** Whether [symbol] is a listed company's. */
    fun knows(symbol: String): Boolean = symbol in symbols

    /** What [symbol]'s company may be called for short: the first word of each of its names, and the ticker. */
    internal fun shortNames(symbol: String): Set<String> = shortNames[symbol].orEmpty()

    /**
     * @return matched symbols in order of first appearance, without duplicates.
     */
    fun match(text: String, inSummary: Boolean = false): List<String> =
        spans(text, inSummary).map { it.symbol }.distinct()

    /**
     * Every mention, with where it sits in [text].
     *
     * The same longest-phrase walk as [match] — which is built on this — so a company the
     * reader can tap in an article body is exactly one the app would have tagged. A name two
     * companies share gives a span for each, at the same place.
     *
     * A story's summary is loose text, full of names of things: [inSummary] also refuses a bulk-listed
     * ticker that is part of a longer capitalised name ("Indian Premier League").
     */
    fun spans(text: String, inSummary: Boolean = false): List<SymbolSpan> {
        val found = scan(text, inSummary).filter { it.symbol != NOBODY }
        if (found.none { it.symbol == SHARED }) return found
        val named = found.map { it.symbol }.filter { it == TataMotors.PASSENGER || it == TataMotors.COMMERCIAL }.distinct()
        val meant = TataMotors.meant(text, named)
        return found.flatMap { span ->
            if (span.symbol == SHARED) meant.map { span.copy(symbol = it) } else listOf(span)
        }
    }

    /** The listed company in each name of [text] that is nobody's: "SBI" in "SBI Securities". */
    internal fun arms(text: String): List<SymbolSpan> =
        scan(text, inSummary = false).filter { it.symbol == NOBODY }.mapNotNull { arm ->
            val first = TOKEN.find(text, arm.start) ?: return@mapNotNull null
            match(first.value).singleOrNull()?.let { SymbolSpan(arm.start, first.range.last + 1, it) }
        }

    private fun scan(text: String, inSummary: Boolean): List<SymbolSpan> {
        val tokens = tokenizeWithRanges(text)
        if (tokens.isEmpty()) return emptyList()
        val found = ArrayList<SymbolSpan>()
        var i = 0
        while (i < tokens.size) {
            var matchedLength = 0
            var matchedSymbol: String? = null
            val maxWindow = minOf(maxPhraseTokens, tokens.size - i)
            // Longest match first, so "bajaj finance" never resolves as "bajaj".
            for (length in maxWindow downTo 1) {
                val key = tokens.subList(i, i + length).joinToString(" ") { it.word }
                val symbol = phrases[key]
                if (symbol != null && !(length == 1 && isOnlyAWord(text, tokens, i, symbol, inSummary))) {
                    matchedLength = length
                    matchedSymbol = symbol
                    break
                }
            }
            if (matchedSymbol != null) {
                found += SymbolSpan(
                    start = tokens[i].start,
                    end = tokens[i + matchedLength - 1].end,
                    symbol = matchedSymbol,
                )
                i += matchedLength
            } else {
                i++
            }
        }
        return found
    }

    /** Whether the lone token at [i], which the table gives to [symbol], is here no company at all. */
    private fun isOnlyAWord(text: String, tokens: List<Token>, i: Int, symbol: String, inSummary: Boolean): Boolean {
        val token = tokens[i]
        val raw = text.substring(token.start, token.end)
        // A newsroom capitalises a company's name; in lower case it is the word. Text with no capitals at all
        // says nothing either way.
        if (raw.none { it.isUpperCase() } && raw.any { it.isLetter() } && text.any { it.isUpperCase() }) return true
        if (symbol == "LTM" && raw == "LTM") return WordTickers.isTwelveMonths(text, token.start, token.end)
        if (symbol == "SBIN" && raw == "SBI" && JAPANS.containsMatchIn(text.substring(0, token.start))) return true
        if (token.word == "supreme" && tokens.getOrNull(i + 1)?.word == "court") return true
        if (symbol == "ITC" && raw == "ITC" && WordTickers.isTaxCredit(text, token.start, token.end)) return true
        if (raw.none { it.isLowerCase() }) return false
        return token.word in WordTickers.CAPITALS_ONLY || (inSummary && isPartOfAnotherName(text, tokens, i))
    }

    /** A bulk ticker with a capitalised word against it that no name of its company has there. */
    private fun isPartOfAnotherName(text: String, tokens: List<Token>, i: Int): Boolean {
        val own = bulkTickers[tokens[i].word] ?: return false
        fun joins(left: Token, right: Token) = text.substring(left.end, right.start) == " " &&
            own.none { name -> name.zipWithNext().any { it.first == left.word && it.second == right.word } }
        fun capitalised(t: Token) = text[t.start].isUpperCase() && t.word != CORPORATE_FORM
        val before = tokens.getOrNull(i - 1)
        val after = tokens.getOrNull(i + 1)
        return (before != null && capitalised(before) && joins(before, tokens[i])) ||
            (after != null && capitalised(after) && joins(tokens[i], after))
    }

    companion object {
        /**
         * Words that are real tickers somewhere but are far more often ordinary English
         * or market jargon in a headline.
         */
        /** Shortest single token a bulk-imported entry may claim on its own. */
        const val MIN_GENERATED_LENGTH = 6

        private val AMBIGUOUS = setOf(
            "india", "bank", "power", "steel", "gas", "oil", "auto", "motor", "motors",
            "cement", "port", "ports", "tata", "birla", "adani", "reliance", "group",
            "share", "shares", "stock", "stocks", "index", "nifty", "sensex", "market",
            "gold", "coal", "metal", "metals", "one", "life", "force", "century",
            // Exchange and regulator abbreviations appear in a large share of market
            // headlines with nothing to do with the listed entity of the same name.
            "bse", "nse", "sebi", "rbi",
            // Tickers that are also ordinary English.
            "sail", "bob", "idea", "just", "best", "care",
            // Bulk-imported names long enough to pass the length rule that are still
            // everyday market prose: "global markets", "global cues".
            "global", "dollar",
            // Part of several company names: "Mehta Hitech" is not Hi-Tech Pipes.
            "hitech",
        )

        /** Stands in the table for a name two companies share; no symbol has this character. */
        private const val SHARED = "~shared"

        /** Stands in the table for a name that is no listed company's. */
        private const val NOBODY = "~nobody"

        private val JAPANS = Regex("\\bJapan['’]s\\s+$")

        private val TOKEN = Regex("[A-Za-z0-9&]+")

        /**
         * Lower-cased words, with stopwords dropped and corporate forms collapsed.
         *
         * Collapsed to [CORPORATE_FORM], not dropped. They used to be dropped along with
         * the stopwords, so "Infosys Ltd" and "Infosys" were one phrase — which also made
         * "Trent Limited" the single word "trent", exactly the claim a bulk-imported
         * entry is forbidden to make. A short-named imported company could then not be
         * tagged by any form of its name, including the full legal one that no river,
         * surname or adjective ever appears as. Kept as a marker, the suffix is what it
         * is in a headline: evidence that the word before it is a company.
         *
         * Nothing is lost for everything else. A phrase matches at the start of its
         * window, so "Infosys" still matches in "Infosys Ltd shares" and the marker after
         * it matches nothing and is stepped over.
         */
        internal fun tokenize(text: String): List<String> =
            tokenizeWithRanges(text).map { it.word }

        /**
         * [tokenize], keeping where each word came from.
         *
         * Lower-casing can change a string's length for a handful of characters outside
         * this alphabet, so the offsets are taken from the original text, and only the
         * matched word is lower-cased.
         */
        private fun tokenizeWithRanges(text: String): List<Token> =
            TOKEN.findAll(text)
                .map { match -> Token(match.value.lowercase(Locale.US), match.range) }
                .filter { it.word !in STOPWORDS }
                .map { if (it.word in CORPORATE_FORMS) it.copy(word = CORPORATE_FORM) else it }
                .toList()

        private data class Token(val word: String, val range: IntRange) {
            val start: Int get() = range.first
            val end: Int get() = range.last + 1
        }

        /** Dropped outright: glue words that distinguish nothing. */
        private val STOPWORDS = setOf("the", "&", "and", "of")

        /** Legal suffixes, which do distinguish something — see [tokenize]. */
        private val CORPORATE_FORMS = setOf(
            "ltd", "limited", "inc", "corp", "corporation", "co", "company", "plc",
            "pvt", "private",
        )

        /**
         * What every corporate form becomes.
         *
         * Outside [TOKEN]'s alphabet on purpose, so no word in a headline can ever
         * tokenize to it by accident — it only exists where a suffix stood.
         */
        private const val CORPORATE_FORM = "~corp"
    }
}
