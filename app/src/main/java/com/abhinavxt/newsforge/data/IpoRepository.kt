package com.abhinavxt.newsforge.data

import android.util.Log
import com.abhinavxt.newsforge.core.ipo.BidBookRow
import com.abhinavxt.newsforge.core.ipo.IpoDetail
import com.abhinavxt.newsforge.core.ipo.IpoListing
import com.abhinavxt.newsforge.core.ipo.IpoParser
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.net.FetchResult
import com.abhinavxt.newsforge.data.net.IpoJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap

/** The board as fetched, and from where. */
data class IpoBoardResult(
    val listings: List<IpoListing>,
    val source: String,
    val fetchedAtMillis: Long,
)

/**
 * IPOs: the grey-market board and each issue's full record from investorgain, NSE's own
 * bid book and issue lists, and news from Google News.
 *
 * Investorgain is first because it is the only public source with the grey-market
 * premium and a company's financials in one record. When it will not answer, the board
 * falls back to NSE's current and upcoming issues, without premiums. Everything is held
 * in memory for [MAX_AGE_MS]; the numbers move a few times a day.
 */
class IpoRepository(
    private val fetcher: FeedFetcher,
    private val research: ResearchRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    @Volatile
    private var board: IpoBoardResult? = null
    private val details = ConcurrentHashMap<Int, Pair<Long, IpoDetail>>()
    private val bidBooks = ConcurrentHashMap<String, Pair<Long, List<BidBookRow>>>()

    fun cachedBoard(): IpoBoardResult? = board

    suspend fun board(force: Boolean = false): IpoBoardResult? = withContext(Dispatchers.IO) {
        board?.takeIf { !force && clock() - it.fetchedAtMillis < MAX_AGE_MS }?.let { return@withContext it }
        val today = today()
        val fresh = investorgainBoard(today)?.let { IpoBoardResult(it, IpoParser.SOURCE_INVESTORGAIN, clock()) }
            ?: nseBoard(today)?.let { IpoBoardResult(it, IpoParser.SOURCE_NSE, clock()) }
        if (fresh != null) board = fresh
        fresh ?: board
    }

    suspend fun detail(id: Int, force: Boolean = false): IpoDetail? = withContext(Dispatchers.IO) {
        details[id]?.takeIf { !force && clock() - it.first < MAX_AGE_MS }?.let { return@withContext it.second }
        val fresh = getJson("$IG_API/cloud/v2/ipo/ipo-detail-read/$id")
            ?.let(IpoJson::detail)
            ?.let { runCatching { IpoParser.detail(it) }.getOrNull() }
        if (fresh != null) details[id] = clock() to fresh
        fresh ?: details[id]?.second
    }

    /** NSE's own category-wise bids for a symbol; empty before bidding or for BSE-only issues. */
    suspend fun bidBook(symbol: String): List<BidBookRow> = withContext(Dispatchers.IO) {
        val key = symbol.trim().uppercase()
        bidBooks[key]?.takeIf { clock() - it.first < MAX_AGE_MS }?.let { return@withContext it.second }
        val rows = getNse("$NSE_API/ipo-active-category?symbol=" + java.net.URLEncoder.encode(key, "UTF-8"))
            ?.let(IpoJson::nseRows)
            ?.let(IpoParser::bidBook)
            .orEmpty()
        if (rows.isNotEmpty()) bidBooks[key] = clock() to rows
        rows
    }

    /** The market's IPO coverage over the last few days. */
    suspend fun news(): List<WebStory> =
        research.searchNews("IPO (GMP OR subscription OR listing OR \"price band\" OR allotment) India when:4d", limit = 30)

    /** One issuer's coverage. */
    suspend fun newsFor(name: String): List<WebStory> =
        research.searchNews("\"${ResearchRepository.shortName(name)}\" IPO when:30d", limit = 12)

    private suspend fun investorgainBoard(today: LocalDate): List<IpoListing>? {
        // The month and year in the path must be valid but do not filter: the report
        // returns every current issue whatever they say. `v` is the site's own
        // quarter-hour cache key.
        val fy = if (today.monthValue >= 4) "${today.year}-${(today.year + 1) % 100}" else "${today.year - 1}-${today.year % 100}"
        val url = "$IG_API/cloud/v2/report/data-read/331/1/${today.monthValue}/${today.year}/$fy/0/all" +
            "?search=&v=${clock() / 900_000}"
        val rows = getJson(url)?.let(IpoJson::board) ?: return null
        return IpoParser.board(rows, today).takeIf { it.isNotEmpty() }
    }

    private suspend fun nseBoard(today: LocalDate): List<IpoListing>? = coroutineScope {
        val current = async { getNse("$NSE_API/ipo-current-issue")?.let(IpoJson::nseRows) }
        val upcoming = async { getNse("$NSE_API/all-upcoming-issues?category=ipo")?.let(IpoJson::nseRows) }
        val rows = current.await().orEmpty() + upcoming.await().orEmpty()
        IpoParser.nseIssues(rows, today).distinctBy { it.symbol ?: it.name }.takeIf { it.isNotEmpty() }
    }

    private fun today(): LocalDate = Instant.ofEpochMilli(clock()).atZone(MarketClock.ZONE).toLocalDate()

    private suspend fun getJson(url: String): ByteArray? = fetch(url) {
        fetcher.fetch(url = url, validators = null, referer = IG_HOME, accept = JSON)
    }

    private suspend fun getNse(url: String): ByteArray? = fetch(url) {
        fetcher.fetch(url = url, validators = null, referer = FeedFetcher.NSE_HOME, prime = true, accept = JSON)
    }

    private suspend inline fun fetch(url: String, call: () -> FetchResult): ByteArray? {
        val result = try {
            call()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "fetch failed: $url", e)
            return null
        }
        if (result !is FetchResult.Success) {
            Log.w(TAG, "$url: $result")
            return null
        }
        return result.bytes
    }

    private companion object {
        const val TAG = "IpoRepository"
        const val IG_API = "https://webnodejs.investorgain.com"
        const val IG_HOME = "https://www.investorgain.com/"
        const val NSE_API = "https://www.nseindia.com/api"
        const val JSON = "application/json, text/plain, */*"
        const val MAX_AGE_MS = 10L * 60 * 1000
    }
}
