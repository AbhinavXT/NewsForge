package com.abhinavxt.newsforge.data.net

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Primes NSE's session only when needed: before the first request, and again after a refusal,
 * once for however many requests were refused together.
 */
class NsePrimer(private val prime: suspend () -> Unit) {
    private val priming = Mutex()

    @Volatile private var primes = 0
    @Volatile private var doubted = false

    /**
     * [ask] is one unprimed request, made a second time when NSE refuses the first. No answer at all is
     * returned as it is, since waiting out more timeouts helps nobody; the next request primes first, in
     * case it was a dead session that hung.
     */
    suspend fun fetch(ask: suspend () -> FetchResult): FetchResult {
        if (primes == 0 || doubted) primeAfter(primes)
        val seen = primes
        val first = ask()
        if (first is FetchResult.Success) return first
        // A file refused for its size was served: asking again would only download it again.
        if (first is FetchResult.Failure && first.message == FeedFetcher.TOO_LARGE) return first
        if (first.unanswered) {
            doubted = true
            return first
        }
        primeAfter(seen)
        return ask()
    }

    private suspend fun primeAfter(seen: Int) = priming.withLock {
        if (primes == seen) {
            prime()
            doubted = false
            primes++
        }
    }
}

private val FetchResult.unanswered get() = this is FetchResult.Failure && status == -1

/** Company filings from NSE, for every reader of them: one request at a time, [GAP_MS] apart. */
class NseFilingsClient(private val fetcher: FeedFetcher, private val clock: () -> Long = System::currentTimeMillis) {
    private val asking = Mutex()
    private val primer = NsePrimer { fetcher.primeNse() }

    @Volatile private var lastAt = 0L

    /** The rows of an NSE list, [path] being what follows /api/. Null when NSE did not answer. */
    suspend fun list(path: String): List<Map<String, String?>>? =
        get("https://www.nseindia.com/api/$path")?.let { runCatching { ExtraJson.nseList(it) }.getOrNull() }

    suspend fun get(url: String): ByteArray? = asking.withLock {
        val wait = lastAt + GAP_MS - clock()
        if (wait > 0) delay(wait.coerceAtMost(GAP_MS))
        try {
            val first = primer.fetch { ask(url) }
            // One filing list missed is a gap in the reader's news, so a dropped connection gets a second try.
            ((if (first.unanswered) primer.fetch { ask(url) } else first) as? FetchResult.Success)?.bytes
        } finally {
            lastAt = clock()
        }
    }

    private suspend fun ask(url: String): FetchResult =
        fetcher.fetch(url = url, validators = null, referer = FeedFetcher.NSE_HOME, accept = "application/json,application/xml,*/*")

    private companion object { const val GAP_MS = 1_000L }
}
