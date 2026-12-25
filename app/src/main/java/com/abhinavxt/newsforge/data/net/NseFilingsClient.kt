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

    /** [ask] is one unprimed request; it is made a second time when the first is not a success. */
    suspend fun fetch(ask: suspend () -> FetchResult): FetchResult {
        if (primes == 0) primeAfter(0)
        val seen = primes
        val first = ask()
        if (first is FetchResult.Success) return first
        primeAfter(seen)
        return ask()
    }

    private suspend fun primeAfter(seen: Int) = priming.withLock {
        if (primes == seen) {
            prime()
            primes++
        }
    }
}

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
            (primer.fetch { ask(url) } as? FetchResult.Success)?.bytes
        } finally {
            lastAt = clock()
        }
    }

    private suspend fun ask(url: String): FetchResult =
        fetcher.fetch(url = url, validators = null, referer = FeedFetcher.NSE_HOME, accept = "application/json,application/xml,*/*")

    private companion object { const val GAP_MS = 1_000L }
}
