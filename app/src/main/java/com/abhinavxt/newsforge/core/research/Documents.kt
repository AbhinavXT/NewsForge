package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.links.Filing
import org.jsoup.Jsoup
import org.jsoup.nodes.Element
import java.time.LocalDate
import java.time.MonthDay
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale

enum class DocumentKind(val label: String) {
    ANNUAL_REPORT("Annual reports"),
    SLIDES("Investor slides"),
    CALL("Transcripts and recordings"),
    RATING("Credit ratings"),
    ANNOUNCEMENT("Announcements"),
}

/**
 * One thing a company published. [url] is https or null. [host] is set when the link leads
 * somewhere other than an exchange or a rating agency, so the reader sees where it goes.
 */
data class Document(
    val kind: DocumentKind,
    val title: String,
    val date: String?,
    val agency: String?,
    val url: String?,
    val host: String? = null,
    val text: String? = null,
)

/** What a company page lists. A null list means the page has no such section, which is not "none". */
data class PageDocuments(
    val annualReports: List<Document>?,
    val slides: List<Document>?,
    val calls: List<Document>?,
    val ratings: List<Document>?,
) {
    fun of(kind: DocumentKind): List<Document>? = when (kind) {
        DocumentKind.ANNUAL_REPORT -> annualReports
        DocumentKind.SLIDES -> slides
        DocumentKind.CALL -> calls
        DocumentKind.RATING -> ratings
        DocumentKind.ANNOUNCEMENT -> null
    }
}

data class SavedDocuments(val documents: PageDocuments, val readAtMillis: Long)

/**
 * The documents of a company, read from its Screener.in page and NSE's announcements. The page's
 * "AI Summary" buttons and its one-line summaries of announcements are not taken.
 */
object Documents {

    private val TRUSTED = listOf(
        "bseindia.com", "nseindia.com", "nseindia.in", "icra.in", "careratings.com", "crisil.com",
        "indiaratings.co.in", "acuite.in", "brickworkratings.com", "infomerics.com",
    )
    private val AGENCIES = mapOf("icra" to "ICRA", "care" to "CARE", "crisil" to "CRISIL", "fitch" to "Fitch", "bse" to "BSE", "nse" to "NSE")
    private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US)
    private val SHORT_DAY: DateTimeFormatter =
        DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("d MMM").toFormatter(Locale.US)
    private val SPACES = Regex("\\s+")

    /** Null when [html] is not a company page. [readOn] is when the page was read. */
    fun parse(html: String, readOn: LocalDate): PageDocuments? {
        val doc = Jsoup.parse(html)
        if (doc.selectFirst("#top-ratios li") == null) return null
        val blocks = doc.select("section#documents div.documents")
        fun rows(heading: String): List<Element>? =
            blocks.firstOrNull { it.selectFirst("h3")?.text() == heading }?.select("ul.list-links > li")

        val calls = rows("Concalls")
        fun chips(vararg names: Pair<String, String>, kind: DocumentKind): List<Document>? = calls?.flatMap { li ->
            val month = li.selectFirst("> div.nowrap")?.text()
            // A chip with nothing behind it is a plain div, so only links are read.
            li.select("> a[href]").mapNotNull { a ->
                val title = names.firstOrNull { it.first == a.text() }?.second ?: return@mapNotNull null
                linked(kind, title, month, null, a.attr("href"))
            }
        }

        return PageDocuments(
            annualReports = rows("Annual reports")?.mapNotNull { li ->
                val a = li.selectFirst("> a[href]") ?: return@mapNotNull null
                val from = li.selectFirst("> div > span")?.text()?.removePrefix("from ")
                linked(DocumentKind.ANNUAL_REPORT, a.ownText(), null, from?.let(::agency), a.attr("href"))
            },
            slides = chips("PPT" to "Investor slides", kind = DocumentKind.SLIDES),
            calls = chips("Transcript" to "Transcript", "REC" to "Recording", kind = DocumentKind.CALL),
            ratings = rows("Credit ratings")?.mapNotNull { li ->
                val a = li.selectFirst("> a[href]") ?: return@mapNotNull null
                // "20 Aug from icra", with a year when it is not the current one.
                val line = a.selectFirst("div")?.text().orEmpty()
                val on = line.substringBefore(" from ").trim()
                val by = line.substringAfter(" from ", "").trim()
                val date = ratingDate(on, readOn)?.let(DAY::format) ?: on.ifEmpty { null }
                linked(DocumentKind.RATING, a.ownText(), date, by.ifEmpty { null }?.let(::agency), a.attr("href"))
            },
        )
    }

    /** A date without a year is in [today]'s year, or the year before if that would be in the future. */
    fun ratingDate(text: String, today: LocalDate): LocalDate? {
        runCatching { return LocalDate.parse(text, DAY) }
        val day = runCatching { MonthDay.parse(text, SHORT_DAY) }.getOrNull() ?: return null
        // Back far enough to reach a year that has a 29 February.
        return (today.year downTo today.year - 8).asSequence()
            .filter { day.isValidYear(it) }
            .map { day.atYear(it) }
            .firstOrNull { !it.isAfter(today) }
    }

    /** NSE's filings of one company, newest first, in NSE's own words. */
    fun announcements(filings: List<Filing>): List<Document> = filings.sortedByDescending { it.atMillis }.map { filing ->
        val url = filing.link?.let(::secure)
        Document(
            kind = DocumentKind.ANNOUNCEMENT,
            title = filing.subject.ifBlank { "Announcement" },
            date = DAY.format(java.time.Instant.ofEpochMilli(filing.atMillis).atZone(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE)),
            agency = null,
            url = url,
            host = url?.let(::otherHost),
            text = filing.text.ifBlank { null },
        )
    }

    /** Those with every word of [query] somewhere in the subject or text, ignoring case. */
    fun search(documents: List<Document>, query: String): List<Document> {
        val words = query.trim().split(SPACES).filter { it.isNotEmpty() }
        return documents.filter { d ->
            val all = "${d.title} ${d.text.orEmpty()}"
            words.all { all.contains(it, ignoreCase = true) }
        }
    }

    /** The host of an https link when it is not an exchange or a rating agency. */
    fun otherHost(url: String): String? {
        val host = hostOf(url) ?: return null
        return host.takeIf { TRUSTED.none { host == it || host.endsWith(".$it") } }?.removePrefix("www.")
    }

    private fun hostOf(url: String): String? {
        if (!url.startsWith("https://", ignoreCase = true)) return null
        // A browser reads a backslash as a slash, and what stands before an @ is not the host.
        return url.substring(8).takeWhile { it !in "/?#\\" }.substringAfterLast('@').substringBefore(':')
            .lowercase(Locale.US).ifEmpty { null }
    }

    /** [url] if it is https, with its spaces escaped. */
    private fun secure(url: String): String? = url.trim().takeIf { hostOf(it) != null }?.replace(" ", "%20")

    private fun agency(code: String): String = AGENCIES[code.lowercase(Locale.US)] ?: code.replaceFirstChar { it.uppercase() }

    private fun linked(kind: DocumentKind, title: String, date: String?, agency: String?, href: String): Document? {
        val url = secure(href) ?: return null
        return Document(kind, title.ifBlank { kind.label }, date, agency, url, otherHost(url))
    }
}
