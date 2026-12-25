package com.abhinavxt.newsforge.core.feed

import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.model.FeedSource
import com.abhinavxt.newsforge.core.model.SourceTier
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * The feed list the app starts with.
 *
 * Two kinds of source, for two different reasons.
 *
 * **Google News query feeds** are the market-wide backbone. A publisher's own RSS gives
 * you that publisher; a standing query gives you every outlet Google indexes for that
 * event type, which is what "whole market" actually requires. They are also the only way
 * to cover regulators and ministries without hard-coding government RSS endpoints that
 * change without notice.
 *
 * **Publisher feeds** exist for latency. Google's index lags the source by minutes, which
 * is irrelevant for an overnight brief and very relevant at 09:20.
 *
 * Feed URLs rot constantly, so nothing here is treated as permanent: the storage layer
 * records per-feed success, item count and last error, and the settings screen surfaces
 * them. A feed that dies should be visible, not silently absent.
 */
object DefaultFeeds {

    const val GOOGLE_NEWS = "https://news.google.com/rss/search"

    /**
     * @param window Google News time operator. One day keeps the feed small and current;
     *   the app's own store is what provides history.
     */
    fun googleNews(query: String, window: String = "1d"): String {
        val encoded = URLEncoder.encode("$query when:$window", StandardCharsets.UTF_8.name())
        return "$GOOGLE_NEWS?q=$encoded&hl=en-IN&gl=IN&ceid=IN%3Aen"
    }

    /**
     * Standing queries, one per event type.
     *
     * Split by event rather than by publisher because the categoriser then has a strong
     * prior for free, and because a query that misses can be fixed without affecting the
     * others.
     */
    val QUERY_FEEDS: List<FeedSource> = listOf(
        FeedSource(
            "gn-results", "Results wire",
            googleNews("NSE quarterly results OR Q1 OR Q2 OR Q3 OR Q4 net profit"),
            SourceTier.AGGREGATOR, Category.RESULTS,
        ),
        FeedSource(
            "gn-orders", "Order wins",
            googleNews("company bags order OR wins contract crore India"),
            SourceTier.AGGREGATOR, Category.ORDER_WIN,
        ),
        FeedSource(
            "gn-ma", "Deals and M&A",
            googleNews("India acquisition OR merger OR stake sale crore"),
            SourceTier.AGGREGATOR, Category.MERGER,
        ),
        FeedSource(
            "gn-blocks", "Block and bulk deals",
            googleNews("block deal OR bulk deal NSE BSE"),
            SourceTier.AGGREGATOR, Category.BLOCK_DEAL,
        ),
        FeedSource(
            "gn-enforcement", "Investigations",
            googleNews("Enforcement Directorate OR CBI OR income tax raid company India"),
            SourceTier.WIRE, Category.REGULATORY,
        ),
        FeedSource(
            "gn-pib", "Government releases",
            googleNews("site:pib.gov.in cabinet OR scheme OR policy"),
            SourceTier.OFFICIAL, Category.POLICY,
        ),
        FeedSource(
            "gn-policy", "Policy and tariffs",
            googleNews("India import duty OR export ban OR PLI scheme OR GST council"),
            SourceTier.WIRE, Category.POLICY,
        ),
        FeedSource(
            "gn-fundraise", "IPO and fundraise",
            googleNews("India IPO OR QIP OR buyback OR rights issue"),
            SourceTier.AGGREGATOR, Category.FUNDRAISE,
        ),
        FeedSource(
            "gn-ratings", "Rating actions",
            googleNews("CRISIL OR ICRA OR Moody's rating upgrade OR downgrade India"),
            SourceTier.AGGREGATOR, Category.RATING,
        ),
        FeedSource(
            "gn-global", "Global markets",
            googleNews("Fed OR FOMC OR Wall Street OR crude oil OR dollar index"),
            SourceTier.AGGREGATOR, Category.GLOBAL,
        ),
        FeedSource(
            "gn-geo", "Geopolitics",
            googleNews("sanctions OR ceasefire OR conflict oil supply trade"),
            SourceTier.AGGREGATOR, Category.GEOPOLITICS,
        ),
        FeedSource(
            "gn-sebi-action", "SEBI",
            googleNews("""SEBI order OR "SEBI probe" OR "SEBI notice" OR "Sebi bars""""),
            SourceTier.WIRE, Category.REGULATORY,
        ),
        FeedSource(
            "gn-rbi-policy", "RBI",
            googleNews("RBI repo rate OR penalty OR policy"),
            SourceTier.WIRE, Category.MACRO,
        ),
        FeedSource(
            "gn-actions", "Dividends, splits and bonuses",
            googleNews(""""bonus issue" OR "stock split" OR "interim dividend" OR "record date" India shares -intitle:"share price""""),
            SourceTier.AGGREGATOR, Category.DIVIDEND,
        ),
        FeedSource(
            "gn-people", "CEO and CFO changes",
            googleNews("""CEO OR CFO resigns OR appoints OR "steps down" India company shares -intitle:"share price""""),
            SourceTier.AGGREGATOR, Category.MANAGEMENT,
        ),
        FeedSource(
            "gn-promoters", "Promoter stakes and pledges",
            googleNews("""promoter stake OR pledge OR "open offer" India company shares -intitle:"share price""""),
            SourceTier.AGGREGATOR, Category.BLOCK_DEAL,
        ),
        FeedSource(
            "gn-targets", "Broker calls",
            googleNews(""""target price" OR "buy rating" OR "brokerages" shares NSE -intitle:"share price""""),
            SourceTier.AGGREGATOR, Category.PRICE_TARGET,
        ),
        FeedSource(
            "gn-flows", "FII and DII flows",
            googleNews("FII OR FPI OR DII India equities sold OR bought"),
            SourceTier.AGGREGATOR, Category.MACRO,
        ),
    )

    /**
     * Publisher feeds, for speed.
     *
     * Each was read live on 25 December 2026 and had stories from that day. One that dies
     * is cheap: a failing feed is reported on the health screen and skipped, never fatal.
     */
    val PUBLISHER_FEEDS: List<FeedSource> = listOf(
        FeedSource(
            "et-markets", "ET Markets",
            "https://economictimes.indiatimes.com/markets/rssfeeds/1977021501.cms",
            SourceTier.WIRE,
        ),
        FeedSource(
            "mint-markets", "Mint Markets",
            "https://www.livemint.com/rss/markets",
            SourceTier.WIRE,
        ),
        FeedSource(
            "bl-markets", "BusinessLine Markets",
            "https://www.thehindubusinessline.com/markets/feeder/default.rss",
            SourceTier.WIRE,
        ),
        FeedSource(
            "pulse", "Zerodha Pulse",
            "https://pulse.zerodha.com/feed.php",
            SourceTier.AGGREGATOR,
        ),
        FeedSource(
            "et-stocks", "ET Stocks",
            "https://economictimes.indiatimes.com/markets/stocks/news/rssfeeds/2146843.cms",
            SourceTier.WIRE,
        ),
        FeedSource(
            "et-ipo", "ET IPO",
            "https://economictimes.indiatimes.com/markets/ipos/fpos/rssfeeds/14655708.cms",
            SourceTier.WIRE, Category.FUNDRAISE,
        ),
        FeedSource(
            "mint-companies", "Mint Companies",
            "https://www.livemint.com/rss/companies",
            SourceTier.WIRE,
        ),
        FeedSource(
            "bl-stocks", "BusinessLine Stocks",
            "https://www.thehindubusinessline.com/markets/stock-markets/feeder/default.rss",
            SourceTier.WIRE,
        ),
        FeedSource(
            "bl-companies", "BusinessLine Companies",
            "https://www.thehindubusinessline.com/companies/feeder/default.rss",
            SourceTier.WIRE,
        ),
        FeedSource(
            "bs-markets", "Business Standard Markets",
            "https://www.business-standard.com/rss/markets-106.rss",
            SourceTier.WIRE,
        ),
        FeedSource(
            "bs-companies", "Business Standard Companies",
            "https://www.business-standard.com/rss/companies-101.rss",
            SourceTier.WIRE,
        ),
        FeedSource(
            "cnbc-markets", "CNBC-TV18 Markets",
            "https://www.cnbctv18.com/commonfeeds/v1/cne/rss/market.xml",
            SourceTier.WIRE,
        ),
        FeedSource(
            "cnbc-companies", "CNBC-TV18 Companies",
            "https://www.cnbctv18.com/commonfeeds/v1/cne/rss/companies.xml",
            SourceTier.WIRE,
        ),
        FeedSource(
            "bt-markets", "Business Today Markets",
            "https://www.businesstoday.in/rssfeeds?id=225346",
            SourceTier.WIRE,
        ),
        FeedSource(
            "hindu-business", "The Hindu Business",
            "https://www.thehindu.com/business/feeder/default.rss",
            SourceTier.WIRE,
        ),
        FeedSource(
            "trade-brains", "Trade Brains",
            "https://tradebrains.in/feed/",
            SourceTier.AGGREGATOR,
        ),
        // These publish no working feed of their own, so Google's index stands in for one.
        FeedSource(
            "gn-moneycontrol", "Moneycontrol",
            googleNews("site:moneycontrol.com/news stocks OR results OR shares"),
            SourceTier.WIRE,
        ),
        FeedSource(
            "gn-fe", "Financial Express Markets",
            googleNews("site:financialexpress.com/market"),
            SourceTier.WIRE,
        ),
        FeedSource(
            "gn-ndtvprofit", "NDTV Profit",
            googleNews("site:ndtvprofit.com stocks"),
            SourceTier.WIRE,
        ),
        FeedSource(
            "gn-reuters", "Reuters India",
            googleNews("site:reuters.com India shares"),
            SourceTier.WIRE,
        ),
        FeedSource(
            "gn-scanx", "ScanX",
            googleNews("""site:scanx.trade/stock-market-news -intitle:"portfolio news" -intitle:"live update" -intitle:"intraday""""),
            SourceTier.AGGREGATOR,
        ),
        FeedSource(
            "gn-upstox", "Upstox News",
            googleNews("site:upstox.com/news shares OR stocks"),
            SourceTier.AGGREGATOR,
        ),
        FeedSource(
            "gn-movers", "Stocks on the move",
            googleNews(""""shares jump" OR "shares surge" OR "shares fall" OR "upper circuit" OR "lower circuit" India -intitle:"share price""""),
            SourceTier.AGGREGATOR,
        ),
    )

    /**
     * NSE's own filing feeds — the primary record, ahead of any media report of it.
     *
     * These shipped disabled while the session handling was unreliable, which left the
     * app reading about filings in the press instead of reading the filings. They are on
     * now: the gate is handled in NseSession, a refused poll re-primes and retries once,
     * and a poll that is still refused says so in the health screen rather than
     * masquerading as a bad URL.
     *
     * A failing feed here remains cheap. It is reported and skipped, never fatal, and
     * the feed editor's Test button reports the difference between a wrong URL and a
     * rejected session.
     */
    val NSE_FEEDS: List<FeedSource> = listOf(
        FeedSource(
            "nse-announcements", "NSE announcements",
            "https://www.nseindia.com/api/corporate-announcements?index=equities",
            SourceTier.OFFICIAL, kind = FeedKind.NSE_ANNOUNCEMENT,
        ),
        FeedSource(
            "nse-corp-actions", "NSE corporate actions",
            "https://www.nseindia.com/api/corporates-corporateActions?index=equities",
            SourceTier.OFFICIAL, Category.DIVIDEND,
            kind = FeedKind.NSE_CORP_ACTION,
        ),
        FeedSource(
            "nse-board-meetings", "NSE board meetings",
            "https://www.nseindia.com/api/corporate-board-meetings?index=equities",
            SourceTier.OFFICIAL, Category.RESULTS,
            kind = FeedKind.NSE_BOARD_MEETING,
        ),
    )

    val ALL: List<FeedSource> =
        QUERY_FEEDS + PUBLISHER_FEEDS + NSE_FEEDS

    private val BY_ID: Map<String, FeedSource> by lazy { ALL.associateBy { it.id } }

    /**
     * The shipped definition of a built-in feed.
     *
     * Exists so an edit to a built-in is always undoable. Without it, mistyping a URL on
     * a seeded feed leaves the only recovery path as clearing app data.
     */
    fun byId(id: String): FeedSource? = BY_ID[id]
}
