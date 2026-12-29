package com.abhinavxt.newsforge.data

import android.util.Log
import com.abhinavxt.newsforge.core.feed.FeedParser
import com.abhinavxt.newsforge.core.links.Industries
import com.abhinavxt.newsforge.core.links.Industry
import com.abhinavxt.newsforge.core.links.Listed
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.CompanyMatch
import com.abhinavxt.newsforge.core.research.Documents
import com.abhinavxt.newsforge.core.research.Fundamentals
import com.abhinavxt.newsforge.core.research.SavedAccounts
import com.abhinavxt.newsforge.core.research.SavedDocuments
import com.abhinavxt.newsforge.core.research.ScoreLedger
import com.abhinavxt.newsforge.core.research.ScreenerParser
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.net.FetchResult
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLEncoder
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** A story found on the open web about one company. */
data class WebStory(
    val title: String,
    val source: String?,
    val link: String,
    val publishedAtMillis: Long?,
)

/**
 * Research gathered from public web pages: Screener.in for fundamentals, Google News for
 * the latest coverage.
 *
 * Polite by construction. Company pages are cached on disk for [PAGE_MAX_AGE_MS] (the
 * numbers change quarterly), and requests to Screener go one at a time at least
 * [SCREENER_GAP_MS] apart, so ranking a whole index is a slow trickle, not a burst.
 * Failures are quiet: a missing source drops its section from the report.
 */
/** Web stories held on one stock; each list is null until its search has answered once. */
data class WebHeadlines(
    val news: List<WebStory>? = null,
    val targets: List<WebStory>? = null,
    /** When each search last answered. */
    val newsAt: Long = 0,
    val targetsAt: Long = 0,
    /** The last request of each was refused. */
    val newsRefused: Boolean = false,
    val targetsRefused: Boolean = false,
) {
    /** A search was refused, and what stands in its place is over a day old. */
    fun stale(now: Long): Boolean =
        (newsRefused && now - newsAt > STALE_MS) || (targetsRefused && now - targetsAt > STALE_MS)

    private companion object {
        const val STALE_MS = 24L * 60 * 60 * 1000
    }
}

class ResearchRepository(
    private val fetcher: FeedFetcher,
    private val directory: SymbolDirectory,
    private val cacheDir: File,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val parsed = ConcurrentHashMap<String, Fundamentals>()
    private val news = ConcurrentHashMap<String, Pair<Long, List<WebStory>>>()
    private val screenerLock = Mutex()
    private val held = kotlinx.coroutines.flow.MutableStateFlow<Map<String, WebHeadlines>>(emptyMap())

    /** What the web searches last answered on each stock: the one copy that its page and the Desk read. Asks for nothing. */
    val webHeadlines: kotlinx.coroutines.flow.StateFlow<Map<String, WebHeadlines>> = held

    /** Goes up as company pages are stored. */
    val written = kotlinx.coroutines.flow.MutableStateFlow(0)

    @Volatile
    private var lastScreenerAt = 0L

    /** Fundamentals already held, without touching the network. */
    fun cachedFundamentals(symbol: String, maxAgeMillis: Long = PAGE_MAX_AGE_MS): Fundamentals? {
        val key = symbol.trim().uppercase()
        parsed[key]?.let { return it }
        val file = pageFile(key)
        val age = clock() - file.lastModified()
        if (!file.exists() || age > maxAgeMillis) return null
        return runCatching { ScreenerParser.parse(key, readPage(file), file.lastModified()) }.getOrNull()
            // Others take what is in memory as current.
            ?.also { if (age <= PAGE_MAX_AGE_MS) parsed[key] = it }
    }

    /**
     * The accounts on [symbol]'s saved page, however old, so they open offline; null when no saved
     * page reads as a company page. Never asks the network.
     */
    fun savedAccounts(symbol: String): SavedAccounts? {
        val file = pageFile(symbol.trim().uppercase())
        if (!file.exists()) return null
        return runCatching { ScreenerParser.accounts(readPage(file))?.let { SavedAccounts(it, file.lastModified()) } }.getOrNull()
    }

    /** The documents [symbol]'s saved page lists, however old; as [savedAccounts], never asks the network. */
    fun savedDocuments(symbol: String): SavedDocuments? {
        val file = pageFile(symbol.trim().uppercase())
        if (!file.exists()) return null
        return runCatching {
            val readOn = Instant.ofEpochMilli(file.lastModified()).atZone(MarketClock.ZONE).toLocalDate()
            Documents.parse(readPage(file), readOn)?.let { SavedDocuments(it, file.lastModified()) }
        }.getOrNull()
    }

    /** When [symbol]'s page was last stored, or Screener last said it has none; 0 for never. */
    fun pageAt(symbol: String): Long = symbol.trim().uppercase().let { maxOf(pageFile(it).lastModified(), noneFile(it).lastModified()) }

    /** Whether a company page of any age is on the phone. */
    fun hasPage(symbol: String): Boolean = pageFile(symbol.trim().uppercase()).exists()

    /** Screener answered today that it has no accounts for [symbol]: not a failure, and not worth asking again. */
    fun hasNoAccounts(symbol: String): Boolean = noneFile(symbol.trim().uppercase()).let {
        it.exists() && ScoreLedger.dayOf(it.lastModified()) == ScoreLedger.dayOf(clock())
    }

    /** Screener's last word on [symbol], on any day, was that it has no accounts, as for a fund. */
    fun isWithoutAccounts(symbol: String): Boolean = symbol.trim().uppercase().let { noneFile(it).lastModified() > pageFile(it).lastModified() }

    private fun noneFile(symbol: String): File = File(File(cacheDir, "screener"), "$symbol.none")

    /** Market value and a year's sales from cached pages only; no network. */
    suspend fun companySizes(symbols: Collection<String>): Map<String, com.abhinavxt.newsforge.core.research.CompanySize> =
        withContext(Dispatchers.IO) {
            symbols.associateWith { cachedFundamentals(it)?.let(com.abhinavxt.newsforge.core.research.CompanySize::of) }
                .filterValues { it != null }
                .mapValues { it.value!! }
        }

    /**
     * Fundamentals for [symbol]: from cache when fresh, else Screener's consolidated page,
     * else its standalone one (companies without subsidiaries file only that).
     */
    suspend fun fundamentals(symbol: String, force: Boolean = false): Fundamentals? = withContext(Dispatchers.IO) {
        val key = symbol.trim().uppercase()
        // A copy held in memory outlives the day; only a current one saves the request.
        if (!force) cachedFundamentals(key)?.takeIf { clock() - it.fetchedAtMillis <= PAGE_MAX_AGE_MS }?.let { return@withContext it }
        if (!force && hasNoAccounts(key)) return@withContext null
        var none = 0
        for (consolidated in listOf(true, false)) {
            val answer = ask(ScreenerParser.companyUrl(key, consolidated))
            if ((answer as? FetchResult.Failure)?.status == 404) none++
            val html = (answer as? FetchResult.Success)?.bytes?.decodeToString() ?: continue
            if (ScreenerParser.hasNoAccounts(html)) none++
            val result = runCatching { ScreenerParser.parse(key, html, clock()) }.getOrNull() ?: continue
            // A consolidated page with no quarterly numbers means there are no consolidated
            // accounts; the standalone page has them.
            if (consolidated && result.quarters.all { it.netProfit == null }) continue
            runCatching { writePage(pageFile(key), html) }
            parsed[key] = result
            written.update { it + 1 }
            return@withContext result
        }
        if (none == 2) runCatching { noneFile(key).apply { parentFile?.mkdirs(); writeText(""); setLastModified(clock()) } }
        // Stale beats nothing when the site will not answer.
        parsed[key] ?: pageFile(key).takeIf { it.exists() }?.let { file ->
            runCatching { ScreenerParser.parse(key, readPage(file), file.lastModified()) }.getOrNull()
        }
    }

    /**
     * Companies matching [query]: the bundled NSE list first (instant, offline), then
     * Screener's search for names the list does not know.
     */
    suspend fun search(query: String): List<CompanyMatch> {
        val text = query.trim()
        if (text.length < 2) return emptyList()
        val local = runCatching { directory.search(text, limit = 8) }.getOrDefault(emptyList())
            .map { CompanyMatch(it.name, it.symbol) }
        val remote = withContext(Dispatchers.IO) {
            screener(ScreenerParser.searchUrl(text), accept = "application/json")
                ?.let(ScreenerParser::parseSearch).orEmpty()
        }
        return (local + remote).distinctBy { it.symbol }.take(12)
    }

    /** The last fortnight's coverage of a company on Google News, newest first. */
    suspend fun webNews(symbol: String, name: String?): List<WebStory> = withContext(Dispatchers.IO) {
        val key = symbol.trim().uppercase()
        oneAtATime("n:$key", { held.value[key]?.news.orEmpty() }) {
            news[key]?.let { (at, stories) ->
                if (clock() - at < NEWS_MAX_AGE_MS) {
                    if (held.value[key]?.news == null) hold(key) { it.copy(news = stories, newsAt = at) }
                    return@oneAtATime stories
                }
            }
            val company = name?.let(::shortName)?.takeIf { it.isNotBlank() }
            val query = if (company != null) "\"$company\" OR \"$key\" share" else "\"$key\" NSE share"
            val stories = googleNews("$query when:14d")
            if (!stories.isNullOrEmpty()) news[key] = clock() to stories
            hold(key) {
                if (stories == null) it.copy(newsRefused = true)
                else it.copy(news = kept(stories, it.news), newsAt = clock(), newsRefused = false)
            }.news.orEmpty()
        }
    }

    /**
     * Headlines of the last four months that speak of a target on [symbol], beyond the feeds the app reads.
     * Every one of them, with a figure or not; null when the search has never answered. Asks only when what
     * is held is older than [NEWS_MAX_AGE_MS].
     */
    suspend fun targetNews(symbol: String, name: String?): List<WebStory>? = withContext(Dispatchers.IO) {
        val key = symbol.trim().uppercase()
        oneAtATime("t:$key", { held.value[key]?.targets }) {
            held.value[key]?.let { if (it.targets != null && clock() - it.targetsAt < NEWS_MAX_AGE_MS) return@oneAtATime it.targets }
            val company = name?.let(::shortName)?.takeIf { it.isNotBlank() } ?: key
            val stories = googleNews("\"$company\" (\"target price\" OR \"price target\") when:120d", MAX_TARGET_STORIES)
            hold(key) {
                if (stories == null) it.copy(targetsRefused = true)
                else it.copy(targets = kept(stories, it.targets), targetsAt = clock(), targetsRefused = false)
            }.targets
        }
    }

    /** One search's requests: a caller who had to wait takes what the one before got, refusal and all. */
    private class Flight {
        val lock = Mutex()

        @Volatile
        var done = 0
    }

    private val flights = ConcurrentHashMap<String, Flight>()

    private suspend fun <T> oneAtATime(search: String, answered: () -> T, ask: suspend () -> T): T {
        val flight = flights.getOrPut(search) { Flight() }
        val seen = flight.done
        return flight.lock.withLock { if (flight.done != seen) answered() else ask().also { flight.done++ } }
    }

    /** The stock written to goes to the end; past [KEPT_STOCKS] the first goes. */
    private fun hold(key: String, change: (WebHeadlines) -> WebHeadlines): WebHeadlines =
        held.updateAndGet { all ->
            val next = LinkedHashMap(all)
            next[key] = change(next.remove(key) ?: WebHeadlines())
            while (next.size > KEPT_STOCKS) next.remove(next.keys.first())
            next
        }.getValue(key)

    /** An empty answer never replaces stories already held. */
    private fun kept(answer: List<WebStory>, before: List<WebStory>?) = if (answer.isEmpty()) before ?: answer else answer

    /** Every industry Screener sorts companies into. */
    suspend fun industries(): List<Industry> = withContext(Dispatchers.IO) { marketPage("market", Industries.URL)?.let(Industries::parse).orEmpty() }

    /**
     * The NSE companies in one industry, largest first.
     *
     * shortcut: the first page only, so the smallest names of a big industry are missing; follow the pager if they matter.
     */
    suspend fun companiesIn(industry: Industry): List<Listed> = withContext(Dispatchers.IO) {
        marketPage(industry.url.trimEnd('/').substringAfterLast('/'), industry.url)?.let(Industries::companies).orEmpty()
    }

    /** Kept a month: who is in which industry hardly changes, and there are dozens of pages. */
    private suspend fun marketPage(key: String, url: String): String? {
        val file = File(File(cacheDir, "industries"), "$key.html.gz")
        if (file.exists() && clock() - file.lastModified() < INDUSTRY_MAX_AGE_MS) runCatching { return readPage(file) }
        val html = screener(url) ?: return file.takeIf { it.exists() }?.let { runCatching { readPage(it) }.getOrNull() }
        runCatching { writePage(file, html) }
        return html
    }

    /**
     * Any Google News search, newest first, cached like [webNews] under the query itself.
     * The IPO screens use it for the market's IPO coverage and for one issuer's.
     */
    suspend fun searchNews(query: String, limit: Int = MAX_STORIES): List<WebStory> = withContext(Dispatchers.IO) {
        val key = "q:$query"
        news[key]?.let { (at, stories) -> if (clock() - at < NEWS_MAX_AGE_MS) return@withContext stories.take(limit) }
        val stories = googleNews(query, limit).orEmpty()
        if (stories.isNotEmpty()) news[key] = clock() to stories
        stories
    }

    private suspend fun googleNews(query: String, limit: Int = MAX_STORIES): List<WebStory>? {
        val url = "https://news.google.com/rss/search?q=" +
            URLEncoder.encode(query, "UTF-8") + "&hl=en-IN&gl=IN&ceid=IN:en"
        val result = try {
            fetcher.fetch(url = url, validators = null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "news search failed: $query", e)
            null
        }
        return (result as? FetchResult.Success)?.let { success ->
            // A page that is no feed, such as a refusal, is no answer.
            runCatching { FeedParser.parse(success.bytes).items }.getOrNull()?.map { item ->
                WebStory(
                    title = FeedParser.stripPublisherSuffix(item.title, item.sourceName),
                    source = item.sourceName,
                    link = item.link,
                    publishedAtMillis = item.publishedAtMillis,
                )
            }
        }
            ?.distinctBy { it.title.lowercase() }
            ?.sortedByDescending { it.publishedAtMillis ?: 0L }
            ?.take(limit)
    }

    /** One Screener request at a time, spaced out; the body as text, or null. */
    private suspend fun screener(url: String, accept: String = "text/html"): String? =
        (ask(url, accept) as? FetchResult.Success)?.bytes?.decodeToString()

    /** Failures are logged without the address, which names a stock the reader may hold. */
    private suspend fun ask(url: String, accept: String = "text/html"): FetchResult? = screenerLock.withLock {
        val wait = lastScreenerAt + SCREENER_GAP_MS - clock()
        if (wait > 0) delay(wait)
        lastScreenerAt = clock()
        val result = try {
            fetcher.fetch(url = url, validators = null, accept = accept)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "screener fetch failed: ${e.javaClass.simpleName}")
            return@withLock null
        }
        if (result !is FetchResult.Success) Log.w(TAG, "screener: ${(result as? FetchResult.Failure)?.status ?: result.javaClass.simpleName}")
        result
    }

    private fun pageFile(symbol: String): File = File(File(cacheDir, "screener"), "$symbol.html.gz")

    private fun readPage(file: File): String =
        GZIPInputStream(file.inputStream()).use { it.readBytes().decodeToString() }

    private fun writePage(file: File, html: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        GZIPOutputStream(tmp.outputStream()).use { it.write(html.toByteArray()) }
        tmp.renameTo(file)
    }

    companion object {
        private const val TAG = "ResearchRepository"
        const val PAGE_MAX_AGE_MS = 24L * 60 * 60 * 1000
        /** For the scan alerts, which may refresh only some of the pages a day. */
        const val ALERT_PAGE_MAX_AGE_MS = 7 * PAGE_MAX_AGE_MS
        const val INDUSTRY_MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000
        const val NEWS_MAX_AGE_MS = 20L * 60 * 1000
        const val SCREENER_GAP_MS = 1_500L
        const val MAX_STORIES = 15
        const val MAX_TARGET_STORIES = 60
        /** Stocks whose web headlines are held at once. */
        const val KEPT_STOCKS = 30

        /** "State Bank of India Ltd." → "State Bank of India", which is how papers write it. */
        internal fun shortName(name: String): String =
            name.replace(Regex("""(?i)\b(ltd|limited|ltd\.)\.?\s*$"""), "").trim().trimEnd('.', ',')
    }
}
