package com.abhinavxt.newsforge.data.net

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Company filings from NSE, for every reader of them: one request at a time, [GAP_MS] apart. */
class NseFilingsClient(private val fetcher: FeedFetcher, private val clock: () -> Long = System::currentTimeMillis) {
    private val asking = Mutex()

    @Volatile private var lastAt = 0L

    /** The rows of an NSE list, [path] being what follows /api/. Null when NSE did not answer. */
    suspend fun list(path: String): List<Map<String, String?>>? =
        get("https://www.nseindia.com/api/$path")?.let { runCatching { ExtraJson.nseList(it) }.getOrNull() }

    suspend fun get(url: String): ByteArray? = asking.withLock {
        val wait = lastAt + GAP_MS - clock()
        if (wait > 0) delay(wait.coerceAtMost(GAP_MS))
        try {
            val first = ask(url, prime = lastAt == 0L)
            (first as? FetchResult.Success ?: ask(url, prime = true) as? FetchResult.Success)?.bytes
        } finally {
            lastAt = clock()
        }
    }

    private suspend fun ask(url: String, prime: Boolean): FetchResult =
        fetcher.fetch(url = url, validators = null, referer = FeedFetcher.NSE_HOME, prime = prime, accept = "application/json,application/xml,*/*")

    private companion object { const val GAP_MS = 1_000L }
}
