package com.abhinavxt.newsforge.core.desk

/**
 * [symbols] are the words in [text] that name a stock; [chart] offers that stock's chart. A
 * [private] one is shown and not stored, for when only running the command shows that it must be.
 */
data class DeskAnswer(
    val text: String,
    val symbols: List<String> = emptyList(),
    val chart: String? = null,
    val private: Boolean = false,
    /** The part of [text] that says nothing of the reader's stocks, stops or trades, for the shade; not stored. */
    val shade: String? = null,
)

/** What a handler returns. A change is handed back, not made, so waiting can be cancelled and changing cannot. */
sealed interface DeskReply {
    data class Say(val answer: DeskAnswer) : DeskReply
    /** Throw [DeskProblem] from [make] only before it writes: it is shown as a refusal. */
    class Change(val make: suspend () -> DeskAnswer) : DeskReply
}

data class DeskSpan(val start: Int, val end: Int, val symbol: String)

object DeskSpans {
    private const val MAX_SYMBOLS = 60
    private const val CHART = ";chart="

    /** Whole, case-sensitive uses of [symbols] in [text], in order; the longest wins where two overlap. */
    fun find(text: String, symbols: List<String>): List<DeskSpan> {
        fun partOfWord(i: Int) = i in text.indices && (text[i].isLetterOrDigit() || text[i] == '&' || text[i] == '-')
        val spans = ArrayList<DeskSpan>()
        for (symbol in symbols.filter { it.isNotEmpty() }.distinct().take(MAX_SYMBOLS).sortedByDescending { it.length }) {
            var at = text.indexOf(symbol)
            while (at >= 0) {
                val end = at + symbol.length
                if (!partOfWord(at - 1) && !partOfWord(end) && spans.none { at < it.end && end > it.start }) {
                    spans += DeskSpan(at, end, symbol)
                }
                at = text.indexOf(symbol, at + 1)
            }
        }
        return spans.sortedBy { it.start }
    }

    /** Those of [symbols] that one of [texts] names, so a row never claims a stock it does not show. */
    fun named(symbols: List<String>, vararg texts: String?): List<String> =
        symbols.distinct().filter { symbol -> texts.any { it != null && symbol in it && find(it, listOf(symbol)).isNotEmpty() } }

    /** "BEL,M&M;chart=BEL", for the log's unused tags column. */
    fun encode(symbols: List<String>, chart: String? = null): String =
        symbols.distinct().take(MAX_SYMBOLS).joinToString(",") + chart?.let { CHART + it }.orEmpty()

    fun decode(tags: String): Pair<List<String>, String?> =
        tags.substringBefore(CHART).split(',').filter { it.isNotEmpty() } to
            tags.substringAfter(CHART, "").ifEmpty { null }
}

/** "1 company", "2 companies". */
internal fun counted(n: Int, noun: String, plural: String = "${noun}s") = "$n ${if (n == 1) noun else plural}"
