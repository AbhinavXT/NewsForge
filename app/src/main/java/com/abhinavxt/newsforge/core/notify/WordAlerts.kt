package com.abhinavxt.newsforge.core.notify

import com.abhinavxt.newsforge.core.feed.FeedDates
import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.feed.NseFilings
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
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
) {
    /** The phrase's words, cut once for all the filings it is looked for in. */
    internal val tokens: List<String> by lazy { WordAlerts.tokens(phrase) }
}

/**
 * One row of NSE's lists as the words read it.
 *
 * @param filedAt when it was filed, or null where the list does not say.
 * @param listedFor the day the row is for, such as an ex-date, where it names one.
 */
data class Filing(
    val id: String,
    val symbol: String,
    val subject: String,
    val text: String,
    val filedAt: Long?,
    val link: String,
    val listedFor: Long? = null,
)

/**
 * What the earlier answers of one of NSE's lists held of rows with no filing time.
 *
 * @param ids the rows seen.
 * @param latest the furthest day any row of the last answer was for.
 */
data class Listed(val ids: Set<String>, val latest: Long?)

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

    internal fun tokens(text: String): List<String> = TOKEN.findAll(text).map { it.value.lowercase(Locale.US) }.toList()

    /** A string cut into words once, however many phrases are then looked for in it. */
    private class Cut(text: String) {
        private val spans = TOKEN.findAll(text).toList()
        private val words = spans.map { it.value.lowercase(Locale.US) }

        fun find(wanted: List<String>): IntRange? {
            if (wanted.isEmpty()) return null
            val start = (0..words.size - wanted.size).firstOrNull { from -> wanted.indices.all { words[from + it] == wanted[it] } }
                ?: return null
            return spans[start].range.first..spans[start + wanted.size - 1].range.last
        }
    }

    /** Where [phrase] stands in [text]: whole words, ignoring case, one after another. Punctuation between them is passed over. */
    fun find(phrase: String, text: String): IntRange? = Cut(text).find(tokens(phrase))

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
            listedFor = FeedDates.parse(row.whenText),
        )
    }

    /**
     * Whether a row with no filing time is taken for newly announced. NSE's list of corporate actions says
     * only the ex-date, so a row not seen before may still be old. All of these must hold, and where one
     * cannot be told the row is listed without ringing:
     * - an earlier answer of the list is remembered, and the row was in none of them;
     * - its day is today or later: a day already past was announced before;
     * - its day is no later than the furthest day in the last answer. A list that is a window by date takes
     *   in old rows at its far end, and those cannot be told from new ones.
     *
     * [match] asks besides that the list had been read since the word was made.
     */
    fun isNew(filing: Filing, before: Listed?, now: Long): Boolean {
        if (before == null || filing.id in before.ids) return false
        val day = filing.listedFor ?: return false
        val today = Instant.ofEpochMilli(now).atZone(MarketClock.ZONE).toLocalDate().atStartOfDay(MarketClock.ZONE)
        return day >= today.toInstant().toEpochMilli() && before.latest != null && day <= before.latest
    }

    /**
     * The match of [filing], if a word in [words] is in its subject or text and takes its stock.
     * A word that would ring it is preferred to one that would not.
     *
     * @param fresh [isNew]'s answer, used only where the list gives no filing time.
     */
    fun match(kind: FeedKind, filing: Filing, words: List<WordAlert>, mine: Set<String>, now: Long, fresh: Boolean = false): WordMatch? {
        val text by lazy(LazyThreadSafetyMode.NONE) { Cut(filing.text) }
        val subject by lazy(LazyThreadSafetyMode.NONE) { Cut(filing.subject) }
        var quiet: WordMatch? = null
        for (word in words) {
            if (!word.everyStock && filing.symbol !in mine) continue
            val inText = text.find(word.tokens)
            val inSubject = if (inText == null) subject.find(word.tokens) ?: continue else null
            // Without a filing time, what the first reading of a list holds was there before the word.
            val ring = filing.filedAt?.let { it >= word.madeAt } ?: (fresh && kind in word.read)
            val match = WordMatch(
                id = filing.id,
                phrase = word.phrase,
                symbol = filing.symbol,
                subject = filing.subject,
                sentence = if (inText != null) sentence(filing.text, inText) else sentence(filing.subject, inSubject!!),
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

    /**
     * What still waits to ring. [rung] holds the keys already in the notified table.
     *
     * @param armedAt when Alerts were last turned on: what was found before it is only listed.
     */
    fun pending(matches: List<WordMatch>, words: List<WordAlert>, rung: Set<String>, now: Long, armedAt: Long = 0): List<WordMatch> =
        matches.filter { match ->
            match.ring && match.foundAt >= armedAt && now - match.foundAt < HELD_MS && key(match) !in rung && words.any { same(it.phrase, match.phrase) }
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
