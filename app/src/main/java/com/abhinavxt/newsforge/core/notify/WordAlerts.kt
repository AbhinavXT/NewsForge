package com.abhinavxt.newsforge.core.notify

import com.abhinavxt.newsforge.core.feed.FeedDates
import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.feed.NseFilings
import java.util.Locale

/**
 * A word or phrase the reader wants to hear of in a company's filing.
 *
 * @param everyStock false for the followed and held stocks only.
 * @param read the filing lists this word has been looked for in at least once.
 */
data class WordAlert(
    val phrase: String,
    val everyStock: Boolean,
    val madeAt: Long,
    val read: Set<FeedKind> = emptySet(),
)

/**
 * One row of NSE's lists as the words read it.
 *
 * @param filedAt when it was filed, or null where the list does not say.
 */
data class Filing(
    val id: String,
    val symbol: String,
    val subject: String,
    val text: String,
    val filedAt: Long?,
    val link: String,
)

/**
 * A filing that holds a word.
 *
 * @param at when it was filed, or first seen where that is not known.
 * @param ring false for one filed before its word was made.
 */
data class WordMatch(
    val id: String,
    val phrase: String,
    val symbol: String,
    val subject: String,
    val sentence: String,
    val link: String,
    val at: Long,
    val foundAt: Long,
    val ring: Boolean,
)

object WordAlerts {

    const val MAX_WORDS = 20
    const val MIN_LETTERS = 3
    const val KEPT_MATCHES = 200

    /** How long a match waits to ring, so that a night of quiet hours does not lose it. */
    const val HELD_MS = 24L * 60 * 60 * 1000

    private const val NAMED = 3
    private const val SENTENCE_LIMIT = 300
    private val TOKEN = Regex("[\\p{L}\\p{M}\\p{N}]+")

    /** A full stop that ends a sentence: not the one in "Rs. 500" or "M/s. Acme Ltd. Pune". */
    private val SENTENCE_END = Regex("(?<!\\b(?:Rs|Ltd|No|Mr|Mrs|Ms|Dr|M/s|Pvt|Co|St))[.!?](?=\\s+\\p{Lu})|\\n")

    /** The phrase as kept, or null when it has under [MIN_LETTERS] letters. */
    fun clean(raw: String): String? = raw.trim().replace(Regex("\\s+"), " ")
        .takeIf { phrase -> phrase.count { it.isLetter() } >= MIN_LETTERS }

    fun same(a: String, b: String): Boolean = tokens(a) == tokens(b)

    private fun tokens(text: String): List<String> = TOKEN.findAll(text).map { it.value.lowercase(Locale.US) }.toList()

    /** Where [phrase] stands in [text]: whole words, ignoring case, one after another. Punctuation between them is passed over. */
    fun find(phrase: String, text: String): IntRange? {
        val wanted = tokens(phrase)
        if (wanted.isEmpty()) return null
        val found = TOKEN.findAll(text).toList()
        val words = found.map { it.value.lowercase(Locale.US) }
        val start = (0..words.size - wanted.size).firstOrNull { words.subList(it, it + wanted.size) == wanted } ?: return null
        return found[start].range.first..found[start + wanted.size - 1].range.last
    }

    /** The sentence of [text] around [at], cut to what a card can hold. */
    fun sentence(text: String, at: IntRange): String {
        val ends = SENTENCE_END.findAll(text).map { it.range.first }.toList()
        val from = ends.lastOrNull { it < at.first }?.plus(1) ?: 0
        val to = ends.firstOrNull { it > at.last }?.plus(1) ?: text.length
        if (to - from <= SENTENCE_LIMIT) return text.substring(from, to).trim()
        val start = maxOf(from, at.first - SENTENCE_LIMIT / 3)
        val end = minOf(to, start + SENTENCE_LIMIT)
        return (if (start > from) "…" else "") + text.substring(start, end).trim() + (if (end < to) "…" else "")
    }

    fun filing(kind: FeedKind, record: Map<String, String?>): Filing? {
        val row = NseFilings.row(kind, record) ?: return null
        val symbol = row.symbol.uppercase(Locale.US)
        // A meeting's date and an ex-date say nothing of when they were announced.
        val filed = when (kind) {
            FeedKind.NSE_ANNOUNCEMENT -> row.whenText
            FeedKind.NSE_BOARD_MEETING -> NseFilings.first(record, "bm_timestamp")
            else -> NseFilings.first(record, "caBroadcastDate")
        }
        return Filing(
            id = NseFilings.filingId(kind, symbol, row.headline, row.whenText),
            symbol = symbol,
            subject = row.headline,
            text = row.detail,
            filedAt = FeedDates.parse(filed),
            link = row.attachment.ifEmpty { NseFilings.landingUrl(kind, symbol, row.headline, row.whenText) },
        )
    }

    /**
     * The match of [filing], if a word in [words] is in its subject or text and takes its stock.
     * A word that would ring it is preferred to one that would not.
     */
    fun match(kind: FeedKind, filing: Filing, words: List<WordAlert>, mine: Set<String>, now: Long): WordMatch? {
        var quiet: WordMatch? = null
        for (word in words) {
            if (!word.everyStock && filing.symbol !in mine) continue
            val inText = find(word.phrase, filing.text)
            if (inText == null && find(word.phrase, filing.subject) == null) continue
            // Without a filing time, what the first reading of a list holds was there before the word.
            val ring = filing.filedAt?.let { it >= word.madeAt } ?: (kind in word.read)
            val match = WordMatch(
                id = filing.id,
                phrase = word.phrase,
                symbol = filing.symbol,
                subject = filing.subject,
                sentence = sentence(filing.text, inText ?: 0..0),
                link = filing.link,
                at = filing.filedAt ?: now,
                foundAt = now,
                ring = ring,
            )
            if (ring) return match
            if (quiet == null) quiet = match
        }
        return quiet
    }

    /** What still waits to ring. [rung] holds the keys already in the notified table. */
    fun pending(matches: List<WordMatch>, words: List<WordAlert>, rung: Set<String>, now: Long): List<WordMatch> =
        matches.filter { match ->
            match.ring && now - match.foundAt < HELD_MS && key(match) !in rung && words.any { same(it.phrase, match.phrase) }
        }.sortedByDescending { it.at }

    fun key(match: WordMatch): String = "word:${match.id}"

    /** One notification's title and lines, naming up to three filings and counting the rest. */
    fun notice(matches: List<WordMatch>): Pair<String, List<String>> {
        val title = if (matches.size == 1) "1 filing has your words" else "${matches.size} filings have your words"
        val lines = matches.take(NAMED).map { "${it.symbol}: ${it.subject} (“${it.phrase}”)" }
        val rest = matches.size - NAMED
        return title to if (rest > 0) lines + "and $rest more" else lines
    }
}
