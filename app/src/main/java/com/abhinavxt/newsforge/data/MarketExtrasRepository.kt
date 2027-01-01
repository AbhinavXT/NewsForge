package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.filing.FilingLinks
import com.abhinavxt.newsforge.core.funds.FundPages
import com.abhinavxt.newsforge.core.funds.FundFacts
import android.util.Log
import com.abhinavxt.newsforge.core.feed.NseSession
import com.abhinavxt.newsforge.data.net.NsePrimer
import com.abhinavxt.newsforge.core.filings.InsiderFiling
import com.abhinavxt.newsforge.core.filings.InsiderTrade
import com.abhinavxt.newsforge.core.filings.Insiders
import com.abhinavxt.newsforge.core.filings.PledgeReading
import com.abhinavxt.newsforge.core.filings.SastDeal
import com.abhinavxt.newsforge.core.funds.EtfQuote
import com.abhinavxt.newsforge.core.funds.FundMatch
import com.abhinavxt.newsforge.core.funds.FundRecord
import com.abhinavxt.newsforge.core.funds.Funds
import com.abhinavxt.newsforge.core.feed.FeedDates
import com.abhinavxt.newsforge.core.links.Filing
import com.abhinavxt.newsforge.core.links.cnbcCloses
import com.abhinavxt.newsforge.core.market.GlobalCue
import com.abhinavxt.newsforge.core.market.GlobalCues
import com.abhinavxt.newsforge.data.net.ExtraJson
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.net.FetchResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** Everything the insider screen shows for the followed list, fetched together. */
data class InsiderBook(
    val trades: List<InsiderTrade>,
    /** Filings whose detail could not be read: still worth a link. */
    val unread: List<InsiderFiling>,
    val sast: List<SastDeal>,
    val pledges: Map<String, PledgeReading>,
    val atMillis: Long,
    /** Names NSE's filing list could not be read for: not the same as having filed nothing. */
    val unanswered: Set<String> = emptySet(),
    /** The same for the pledge list, where a missing entry otherwise means none was listed. */
    val pledgesUnanswered: Set<String> = emptySet(),
    /** Those of [unread] never asked for, being past [MarketExtrasRepository]'s cap. */
    val unopened: List<InsiderFiling> = emptyList(),
    /** True when the takeover-code list or a disclosure's detail did not come. */
    val listsFailed: Boolean = false,
) {
    /** Every request was answered, so this read can be kept. */
    val complete: Boolean get() = unanswered.isEmpty() && pledgesUnanswered.isEmpty() && !listsFailed
}

/**
 * The sources beyond the feeds and the quote poll: world markets overnight (CNBC's public
 * quote service), mutual funds (mfapi.in, which mirrors AMFI's NAV files), and NSE's ETF,
 * insider-trading, takeover-code and pledge lists.
 *
 * Each is asked for when a screen opens rather than on a schedule: none of them changes
 * often enough to be worth a background poll, and two of them are not NSE's to rate-limit.
 */
class MarketExtrasRepository(
    private val fetcher: FeedFetcher,
    private val warn: (String) -> Unit = { Log.w("MarketExtras", it) },
    private val clock: () -> Long = System::currentTimeMillis,
) {

    private val cueState = MutableStateFlow<List<GlobalCue>>(emptyList())
    private var cueAt = 0L

    /** The last overnight read, empty until the first fetch. */
    fun globalCues(): StateFlow<List<GlobalCue>> = cueState.asStateFlow()

    suspend fun refreshGlobal(force: Boolean = false): List<GlobalCue> = withContext(Dispatchers.IO) {
        if (!force && cueState.value.isNotEmpty() && clock() - cueAt < CUE_GAP_MS) return@withContext cueState.value
        val url = "https://quote.cnbc.com/quote-html-webservice/restQuote/symbolType/symbol?symbols=" +
            URLEncoder.encode(GlobalCues.CODES, "UTF-8") +
            "&requestMethod=itv&noform=1&partnerId=2&fund=1&exthrs=1&output=json&events=1"
        val cues = get(url, nse = false)
            ?.let { runCatching { GlobalCues.parse(ExtraJson.cnbcQuotes(it)) }.getOrNull() }
            .orEmpty()
        if (cues.isNotEmpty()) {
            cueState.value = cues
            cueAt = clock()
        }
        cueState.value
    }

    // Funds

    suspend fun searchFunds(query: String): List<FundMatch>? = withContext(Dispatchers.IO) {
        val q = query.trim().takeIf { it.length >= 2 } ?: return@withContext emptyList()
        get("$MFAPI/mf/search?q=" + URLEncoder.encode(q, "UTF-8"), nse = false)
            ?.let { runCatching { Funds.search(ExtraJson.fundSearch(it)) }.getOrNull() }
    }

    private val fundCache = HashMap<Int, Pair<Long, FundRecord>>()

    suspend fun fund(code: Int): FundRecord? = withContext(Dispatchers.IO) {
        synchronized(fundCache) { fundCache[code] }?.let { (at, record) ->
            if (clock() - at < FUND_MAX_AGE_MS) return@withContext record
        }
        val record = get("$MFAPI/mf/$code", nse = false)?.let { bytes ->
            runCatching {
                val (meta, rows) = ExtraJson.fundHistory(bytes)
                Funds.record(meta, rows)
            }.getOrNull()
        }
        if (record != null) synchronized(fundCache) { fundCache[code] = clock() to record }
        record
    }

    private val factsCache = HashMap<Int, Pair<Long, FundFacts>>()
    private var fundPages: Pair<Long, String>? = null

    /** What a fund holds, its costs and who runs it; null when no page could be confirmed as this fund's. */
    suspend fun fundFacts(fund: FundRecord): FundFacts? = withContext(Dispatchers.IO) {
        synchronized(factsCache) { factsCache[fund.code] }?.let { (at, facts) -> if (clock() - at < FACTS_MAX_AGE_MS) return@withContext facts }
        val tried = HashSet<String>()
        suspend fun firstMatch(slugs: List<String>): FundFacts? = slugs.filter(tried::add).firstNotNullOfOrNull { slug ->
            page(FundPages.SITE + slug)?.let { runCatching { FundPages.read(it) }.getOrNull() }?.takeIf { FundPages.isFor(it, fund.code, fund.name) }
        }
        val facts = firstMatch(page(FundPages.houseUrl(fund.house))?.let { FundPages.inHouse(it, fund.name) }.orEmpty().take(2))
            ?: firstMatch(allFundPages()?.let { FundPages.closest(it, fund.name) }.orEmpty())
        if (facts != null) synchronized(factsCache) { factsCache[fund.code] = clock() to facts }
        facts
    }

    private suspend fun allFundPages(): String? = fundPages?.takeIf { clock() - it.first < FACTS_MAX_AGE_MS }?.second
        ?: page(FundPages.ALL)?.also { fundPages = clock() to it }

    private suspend fun page(url: String): String? = get(url, nse = false, accept = "text/html, application/xml, */*")?.decodeToString()

    private var etfCache: Pair<Long, Pair<List<EtfQuote>, String?>>? = null

    /** Every listed ETF with its last NAV, and the date that NAV is for. */
    suspend fun etfs(force: Boolean = false): Pair<List<EtfQuote>, String?>? = withContext(Dispatchers.IO) {
        etfCache?.let { (at, held) -> if (!force && clock() - at < ETF_GAP_MS) return@withContext held }
        val bytes = get("$NSE_API/etf", nse = true) ?: return@withContext etfCache?.second
        val parsed = runCatching {
            Funds.etfs(ExtraJson.nseList(bytes)) to ExtraJson.nseMeta(bytes)["navDate"]
        }.getOrNull() ?: return@withContext etfCache?.second
        if (parsed.first.isNotEmpty()) etfCache = clock() to parsed
        parsed
    }

    // Insiders

    /**
     * Insider trades, takeover-code deals and pledges for [symbols].
     *
     * Insider detail costs a request per disclosure, so only the newest few per name and
     * [MAX_DISCLOSURES] in all are opened; the rest are listed with their link.
     */
    suspend fun insiderBook(symbols: Collection<String>, days: Long = 90): InsiderBook = withContext(Dispatchers.IO) {
        val names = symbols.map { it.uppercase() }.distinct().take(com.abhinavxt.newsforge.core.desk.Notables.INSIDER_STOCKS)
        val today = Instant.ofEpochMilli(clock()).atZone(IST).toLocalDate()
        val since = clock() - days * DAY_MS
        val gate = Semaphore(PARALLEL)
        coroutineScope {
            val filingsJob = names.map { symbol ->
                async {
                    gate.withPermit {
                        get("$NSE_API/corporates-pit-gg?index=equities&symbol=${enc(symbol)}", nse = true)
                            ?.let { runCatching { Insiders.filings(ExtraJson.nseList(it)) }.getOrNull() }
                            ?.filter { (it.filedAtMillis ?: 0L) >= since }
                            ?.take(PER_SYMBOL)
                            .let { symbol to it }
                    }
                }
            }
            val pledgeJob = names.map { symbol ->
                async {
                    gate.withPermit {
                        symbol to get("$NSE_API/corporate-pledgedata?index=equities&symbol=${enc(symbol)}", nse = true)
                            ?.let { runCatching { ExtraJson.nseList(it) }.getOrNull() }
                    }
                }
            }
            val sastJob = async {
                sastDeals(today.minusDays(minOf(days, 30)).format(DMY), today.format(DMY))
            }
            val asked = filingsJob.awaitAll()
            val filings = asked.flatMap { it.second.orEmpty() }.sortedByDescending { it.filedAtMillis ?: 0L }
            val detailed = filings.filter { it.xmlUrl != null }
            val opened = detailed.take(MAX_DISCLOSURES)
            val unfetched = java.util.concurrent.atomic.AtomicBoolean()
            val details = opened.map { filing ->
                async {
                    gate.withPermit {
                        // One the archive says it does not have will not come on a second try either.
                        var gone = false
                        val xml = get(filing.xmlUrl!!, nse = false, notFound = { gone = true })?.decodeToString()?.takeIf(Insiders::isXbrl)
                        if (xml == null && !gone) unfetched.set(true)
                        filing to xml?.let { runCatching { Insiders.disclosure(it, filing) }.getOrNull() }
                    }
                }
            }.awaitAll()
            val read = details.filter { !it.second.isNullOrEmpty() }
            val pledged = pledgeJob.awaitAll()
            val sast = sastJob.await()
            InsiderBook(
                trades = read.flatMap { it.second.orEmpty() }.sortedByDescending { it.filedAtMillis ?: 0L },
                unread = filings - read.map { it.first }.toSet(),
                sast = sast.orEmpty(),
                pledges = pledged.mapNotNull { (s, rows) -> rows?.let { runCatching { Insiders.pledge(it) }.getOrNull() }?.let { s to it } }.toMap(),
                atMillis = clock(),
                unanswered = asked.filter { it.second == null }.map { it.first }.toSet(),
                pledgesUnanswered = pledged.filter { it.second == null }.map { it.first }.toSet(),
                unopened = detailed.drop(MAX_DISCLOSURES),
                listsFailed = sast == null || unfetched.get(),
            )
        }
    }

    private var sastCache: Triple<String, Long, List<SastDeal>>? = null

    /** One market-wide list, so reading stock after stock asks for it once; null when NSE will not answer. */
    private suspend fun sastDeals(from: String, to: String): List<SastDeal>? {
        val url = "$NSE_API/corporate-sast-reg29?index=equities&from_date=$from&to_date=$to"
        sastCache?.let { (held, at, deals) -> if (held == url && clock() - at < SAST_GAP_MS) return deals }
        return get(url, nse = true)?.let { runCatching { Insiders.sast(ExtraJson.nseList(it)) }.getOrNull() }
            ?.also { sastCache = Triple(url, clock(), it) }
    }

    // Company web

    private val closesCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, Map<LocalDate, Double>>>()

    /** Two years of daily closes for one CNBC code; what it calls 1Y holds two. Null when it will not answer. */
    suspend fun dailyCloses(code: String): Map<LocalDate, Double>? = withContext(Dispatchers.IO) {
        closesCache[code]?.let { (at, held) -> if (clock() - at < CLOSES_MAX_AGE_MS) return@withContext held }
        get("https://ts-api.cnbc.com/harmony/app/charts/1Y.json?symbol=${enc(code)}", nse = false)
            ?.let { runCatching { cnbcCloses(ExtraJson.cnbcBars(it)) }.getOrNull() }
            ?.takeIf { it.isNotEmpty() }
            ?.also { closesCache[code] = clock() to it }
    }

    /** Everything one company told NSE in the last two years, or null when NSE will not answer. */
    suspend fun filings(symbol: String, maxAgeMillis: Long = 0): List<Filing>? = withContext(Dispatchers.IO) {
        filingsHeld[symbol]?.let { (at, held) -> if (clock() - at in 0 until maxAgeMillis) return@withContext held }
        val today = Instant.ofEpochMilli(clock()).atZone(IST).toLocalDate()
        val url = "$NSE_API/corporate-announcements?index=equities&symbol=${enc(symbol)}" +
            "&from_date=${today.minusYears(2).format(DMY)}&to_date=${today.format(DMY)}"
        get(url, nse = true)?.let { runCatching { ExtraJson.nseList(it) }.getOrNull() }?.mapNotNull { row ->
            Filing(
                atMillis = FeedDates.parse(row["an_dt"]) ?: return@mapNotNull null,
                subject = row["desc"].orEmpty(),
                // NSE's own summary of the attachment, on the few filings that have one.
                text = row["voiceSummary"]?.takeIf { it.isNotBlank() } ?: row["attchmntText"].orEmpty(),
                link = row["attchmntFile"]?.takeIf { it.startsWith("http") },
            )
        }?.also { filingsHeld[symbol] = clock() to it }
    }

    private val filingsHeld = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<Filing>>>()

    private val shareEventsCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, com.abhinavxt.newsforge.core.portfolio.ShareEvents>>()

    /** One company's dividends, bonuses and splits since [from], and those announced ahead; null when NSE will not answer. */
    suspend fun shareEvents(symbol: String, from: LocalDate): com.abhinavxt.newsforge.core.portfolio.ShareEvents? = withContext(Dispatchers.IO) {
        val key = "$symbol $from"
        shareEventsCache[key]?.let { (at, held) -> if (clock() - at < CLOSES_MAX_AGE_MS) return@withContext held }
        val today = Instant.ofEpochMilli(clock()).atZone(IST).toLocalDate()
        val url = "$NSE_API/corporates-corporateActions?index=equities&symbol=${enc(symbol)}" +
            "&from_date=${from.format(DMY)}&to_date=${today.plusMonths(3).format(DMY)}"
        get(url, nse = true)?.let { runCatching { ExtraJson.nseList(it) }.getOrNull() }
            ?.let { com.abhinavxt.newsforge.core.portfolio.Dividends.parse(it) }
            ?.also { shareEventsCache[key] = clock() to it }
    }

    /** The whole market's corporate actions with an ex-date from [from] to [to]; null when NSE will not answer. */
    suspend fun corporateActions(from: LocalDate, to: LocalDate): List<Map<String, String?>>? = withContext(Dispatchers.IO) {
        val url = "$NSE_API/corporates-corporateActions?index=equities&from_date=${from.format(DMY)}&to_date=${to.format(DMY)}"
        get(url, nse = true)?.let { runCatching { ExtraJson.nseList(it) }.getOrNull() }
    }

    /** A filing's attached PDF, or null when it will not come. */
    suspend fun document(url: String): ByteArray? = withContext(Dispatchers.IO) { get(url, nse = true, accept = "application/pdf,*/*") }

    /**
     * A PDF written to [into] as it arrives: through the exchange's session for its own links, else as asked.
     * For files too large to hold, up to [limit].
     */
    suspend fun documentTo(url: String, into: File, limit: Long): FetchResult = withContext(Dispatchers.IO) {
        suspend fun once(referer: String?) =
            fetcher.fetch(url = url, validators = null, referer = referer, accept = "application/pdf,*/*", into = into, limit = limit)
        try {
            when {
                FilingLinks.isNse(url) -> primer.fetch {
                    val answer = once(FeedFetcher.NSE_HOME)
                    // The gate's block page comes as a 200 too.
                    if (answer is FetchResult.Success && isPage(into)) {
                        FetchResult.Failure(NseSession.REJECTED_STATUS, NseSession.REJECTED_MESSAGE, answer.contentType)
                    } else {
                        answer
                    }
                }
                // BSE is sent what [document] sends every link.
                FilingLinks.isBse(url) -> once(FeedFetcher.NSE_HOME)
                else -> once(null)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // An address that is no address.
            FetchResult.Failure(-1, e.javaClass.simpleName)
        }
    }

    /** Whether what was saved is a web page: it opens with a tag. */
    private fun isPage(file: File): Boolean {
        val head = ByteArray(512)
        val read = file.inputStream().use { it.read(head) }
        return read > 0 && String(head, 0, read, Charsets.UTF_8).trimStart('\uFEFF', ' ', '\t', '\r', '\n').startsWith("<")
    }

    /** This year's days without a cash-market session, or null when NSE will not answer. */
    suspend fun tradingHolidays(): Set<LocalDate>? = withContext(Dispatchers.IO) {
        get("$NSE_API/holiday-master?type=trading", nse = true)?.let { bytes ->
            runCatching { com.abhinavxt.newsforge.data.net.NseJson.rowsUnder(bytes, "CM") }.getOrNull()
        }?.mapNotNull { row ->
            row["tradingDate"]?.let { runCatching { LocalDate.parse(it, HOLIDAY_DATE) }.getOrNull() }
        }?.toSet()
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private val primer = NsePrimer { fetcher.primeNse() }

    private suspend fun get(url: String, nse: Boolean, accept: String = JSON, notFound: () -> Unit = {}): ByteArray? {
        val result = try {
            if (!nse) fetcher.fetch(url = url, validators = null, accept = accept)
            // Primed once and again only after a refusal: priming before each request trebles the load.
            else primer.fetch {
                val answer = fetcher.fetch(url = url, validators = null, referer = FeedFetcher.NSE_HOME, accept = accept)
                if (accept == JSON && answer is FetchResult.Success && NseSession.isBlocked(answer.bytes)) {
                    FetchResult.Failure(NseSession.REJECTED_STATUS, NseSession.REJECTED_MESSAGE)
                } else {
                    answer
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            warn("fetch failed: ${url.substringBefore('?')}: ${e.javaClass.simpleName}")
            return null
        }
        if (result !is FetchResult.Success) {
            if ((result as? FetchResult.Failure)?.status == 404) notFound()
            warn("${url.substringBefore('?')}: ${(result as? FetchResult.Failure)?.status ?: result.javaClass.simpleName}")
            return null
        }
        return result.bytes
    }

    private companion object {
        const val NSE_API = "https://www.nseindia.com/api"
        const val MFAPI = "https://api.mfapi.in"
        const val JSON = "application/json, text/xml, */*"
        const val CUE_GAP_MS = 5L * 60 * 1000
        const val ETF_GAP_MS = 5L * 60 * 1000
        const val SAST_GAP_MS = 60L * 60 * 1000
        /** Holdings change once a month. */
        const val FACTS_MAX_AGE_MS = 24L * 60 * 60 * 1000
        const val FUND_MAX_AGE_MS = 6L * 60 * 60 * 1000
        const val CLOSES_MAX_AGE_MS = 6L * 60 * 60 * 1000
        const val DAY_MS = 24L * 60 * 60 * 1000
        const val PER_SYMBOL = 4
        const val MAX_DISCLOSURES = 30
        const val PARALLEL = 4
        val IST: java.time.ZoneId = java.time.ZoneId.of("Asia/Kolkata")
        val HOLIDAY_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("dd-MMM-yyyy", java.util.Locale.ENGLISH)
        val DMY: DateTimeFormatter = DateTimeFormatter.ofPattern("dd-MM-yyyy")
    }
}
