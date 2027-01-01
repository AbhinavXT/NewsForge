package com.abhinavxt.newsforge.data.net

import com.abhinavxt.newsforge.core.feed.NseSession
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Outcome of one feed poll. */
sealed interface FetchResult {

    /**
     * Body downloaded. [validators] are stored for the next poll.
     *
     * @param contentType the declared media type, `type/subtype` with no parameters.
     */
    data class Success(
        val bytes: ByteArray,
        val validators: CacheValidators,
        val contentType: String? = null,
    ) : FetchResult {
        // ByteArray in a data class needs these; the generated ones compare references.
        override fun equals(other: Any?): Boolean =
            this === other || (other is Success && bytes.contentEquals(other.bytes) &&
                validators == other.validators && contentType == other.contentType)

        override fun hashCode(): Int =
            31 * (31 * bytes.contentHashCode() + validators.hashCode()) + contentType.hashCode()
    }

    /** Server confirmed nothing changed. Cheapest possible poll. */
    data class NotModified(val validators: CacheValidators) : FetchResult

    /**
     * @param status HTTP status, or -1 when the request never completed.
     * @param contentType the declared media type, when the server got as far as sending
     *   one — a body refused for size is often a file the caller should not want anyway.
     */
    data class Failure(
        val status: Int,
        val message: String,
        val contentType: String? = null,
    ) : FetchResult
}

/**
 * Fetches a feed over HTTP with conditional-request support.
 *
 * Uses `enqueue` inside [suspendCancellableCoroutine] rather than a blocking `execute` on
 * `Dispatchers.IO`, so that cancelling the sync — the user backgrounding the app mid
 * refresh, or WorkManager stopping the worker — actually cancels the in-flight call
 * instead of leaving it to finish into a dead scope.
 */
class FeedFetcher(private val client: OkHttpClient) {

    /**
     * Primes a session against NSE before the first API call of a run.
     *
     * NSE's JSON endpoints reject a request that arrives without the cookies a browser
     * would have picked up from the site itself — the symptom is a 401 or an HTML block
     * page served with a 200, not a clean error. Fetching the site's own pages first and
     * keeping their cookies is what makes the API usable at all.
     *
     * Walks every page in [NseSession.WARMUP_PAGES] rather than just the home page, and
     * each one after the first is fetched with the previous as its referer, which is what
     * a browser would send. Success means at least one page answered: the endpoints need
     * the cookies, and a partial warm-up that yields some of them is worth trying against
     * rather than abandoning the refresh over.
     */
    suspend fun primeNse(): Boolean {
        var primed = false
        var referer: String? = null
        for (page in NseSession.WARMUP_PAGES) {
            val result = request(page, validators = null, referer = referer)
            if (result is FetchResult.Success || result is FetchResult.NotModified) primed = true
            referer = page
        }
        return primed
    }

    /**
     * Throws away the NSE session so the next prime starts clean.
     *
     * Needed because the jar merges cookies by name rather than replacing the host's set.
     * That is right for collecting a session spread across several responses and wrong
     * for recovering from a poisoned one: a cookie the gate has decided it dislikes is
     * not expired, so it survives every re-prime and every retry fails identically.
     */
    fun resetNseSession() {
        (client.cookieJar as? ClearableCookieJar)?.clear(NSE_SITE)
    }

    suspend fun fetch(
        url: String,
        validators: CacheValidators?,
        referer: String? = null,
        prime: Boolean = false,
        /**
         * Sent as a POST body. It goes through the same call path as a fetch deliberately:
         * the timeouts, the size guard and the error shape are all things a post wants too.
         */
        body: String? = null,
        /** Overrides the feed-flavoured default, e.g. for a web page wanted as HTML. */
        accept: String = ACCEPT,
        /** The type [body] is sent as, for the one caller that posts a form. */
        bodyType: String = TEXT_PLAIN_TYPE,
        /** Where a download is written instead of being held: [FetchResult.Success] then carries no bytes. */
        into: File? = null,
        /** The most [into] may grow to, past which the answer is a [TOO_LARGE] failure. */
        limit: Long = HttpCache.MAX_BODY_BYTES,
    ): FetchResult {
        if (prime) primeNse()
        return request(url, validators, referer, body, accept, bodyType, into, limit)
    }

    /** The same client, with longer for a file of some megabytes. */
    private val downloads by lazy { client.newBuilder().callTimeout(3, TimeUnit.MINUTES).build() }

    private suspend fun request(
        url: String,
        validators: CacheValidators?,
        referer: String?,
        body: String? = null,
        accept: String = ACCEPT,
        bodyType: String = TEXT_PLAIN_TYPE,
        into: File? = null,
        limit: Long = HttpCache.MAX_BODY_BYTES,
    ): FetchResult =
        suspendCancellableCoroutine { continuation ->
            val builder = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Accept", accept)
            // NSE checks both; a request without them reads as automated and is blocked.
            if (referer != null) {
                builder.header("Referer", referer)
                builder.header("Accept-Language", "en-US,en;q=0.9")
                builder.header("X-Requested-With", "XMLHttpRequest")
            }
            for ((name, value) in HttpCache.conditionalHeaders(validators)) {
                builder.header(name, value)
            }

            if (body != null) builder.post(body.toRequestBody(bodyType.toMediaType()))

            val call = (if (into == null) client else downloads).newCall(builder.build())
            continuation.invokeOnCancellation { call.cancel() }

            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    // Keyed on the continuation rather than on `call.isCanceled()`: a call
                    // cancelled by anything other than our own `invokeOnCancellation` would
                    // otherwise return here without resuming, and nothing else would ever
                    // complete this coroutine. Resuming a cancelled one is a no-op.
                    if (!continuation.isActive) return
                    continuation.resume(
                        FetchResult.Failure(-1, e.message ?: e.javaClass.simpleName)
                    )
                }

                override fun onResponse(call: Call, response: Response) {
                    // Anything thrown here would land on an OkHttp dispatcher thread with
                    // the continuation still suspended — the sync would hang until the
                    // scope was cancelled, with no timeout to save it. A failed read is a
                    // failed poll, which the caller already knows how to record.
                    val result = try {
                        if (into == null) readResponse(response, validators) else saveResponse(response, into, limit)
                    } catch (e: Exception) {
                        // The body is already closed: readResponse wraps everything in
                        // `response.use`, whose finally runs on the way out.
                        FetchResult.Failure(-1, e.message ?: e.javaClass.simpleName)
                    }
                    // Nobody is left to tidy up a file written for a cancelled call.
                    if (continuation.isActive) continuation.resume(result) else into?.delete()
                }
            })
        }

    private fun saveResponse(response: Response, into: File, limit: Long): FetchResult =
        response.use {
            if (!response.isSuccessful) return FetchResult.Failure(response.code, response.message.ifBlank { "HTTP error" })
            val body = response.body
            val type = body.contentType()?.let { "${it.type}/${it.subtype}" }
            if (body.contentLength() > limit) return FetchResult.Failure(response.code, TOO_LARGE, type)
            var total = 0L
            into.outputStream().use { out ->
                val from = body.byteStream()
                val chunk = ByteArray(64 * 1024)
                while (total <= limit) {
                    val read = from.read(chunk)
                    if (read < 0) break
                    total += read
                    if (total <= limit) out.write(chunk, 0, read)
                }
            }
            if (total > limit) return FetchResult.Failure(response.code, TOO_LARGE, type)
            FetchResult.Success(ByteArray(0), CacheValidators(), type)
        }

    private fun readResponse(response: Response, previous: CacheValidators?): FetchResult =
        response.use {
            val fresh = HttpCache.validatorsFrom({ name -> response.header(name) }, previous)

            if (response.code == HTTP_NOT_MODIFIED) {
                return FetchResult.NotModified(fresh)
            }
            if (!response.isSuccessful) {
                return FetchResult.Failure(response.code, response.message.ifBlank { "HTTP error" })
            }

            val body = response.body ?: return FetchResult.Failure(response.code, "Empty body")
            val type = body.contentType()?.let { "${it.type}/${it.subtype}" }
            // Declared length first, so an honest server saves us the download entirely.
            if (HttpCache.isTooLarge(body.contentLength().takeIf { it >= 0 })) {
                return FetchResult.Failure(response.code, "Body larger than the feed limit", type)
            }
            val bytes = try {
                // Then the real limit, because a chunked response declares nothing.
                HttpCache.readBounded(body.byteStream())
                    ?: return FetchResult.Failure(
                        response.code, "Body larger than the feed limit", type,
                    )
            } catch (e: IOException) {
                return FetchResult.Failure(response.code, e.message ?: "Read failed")
            }
            if (bytes.isEmpty()) {
                return FetchResult.Failure(response.code, "Empty body")
            }
            FetchResult.Success(bytes, fresh, type)
        }

    companion object {
        private const val HTTP_NOT_MODIFIED = 304

        /**
         * An honest, identifiable agent. Feeds are a published interface and several
         * publishers reject the default OkHttp string outright.
         */
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/124.0 Mobile Safari/537.36 NewsForge/0.1"

        private const val ACCEPT =
            "application/rss+xml, application/atom+xml, application/xml;q=0.9, text/xml;q=0.8, */*;q=0.5"

        const val NSE_HOME = NseSession.HOME

        /** The message of a download refused for its size. */
        const val TOO_LARGE = "Larger than the download limit"

        /** Cookie-jar key for the exchange, which groups www and the archives host. */
        const val NSE_SITE = "nseindia.com"

        private const val TEXT_PLAIN_TYPE = "text/plain; charset=utf-8"

        /** Lets a caller drop one site's cookies without reaching into the jar's type. */
        interface ClearableCookieJar : CookieJar {
            /** @param site registrable domain, as [SessionCookies.keyFor] spells it. */
            fun clear(site: String)
        }

        /**
         * In-memory cookie jar.
         *
         * Deliberately not persisted: NSE's session cookies are short-lived, and a stale
         * one carried across a restart fails in the same silent way as having none. Each
         * process primes once and re-primes when a call is rejected.
         */
        private class SessionCookies : ClearableCookieJar {
            /**
             * Concurrent because it has to be: OkHttp calls a [CookieJar] from whichever
             * dispatcher thread runs the call, and a refresh has several in flight.
             */
            private val store = ConcurrentHashMap<String, Map<String, Cookie>>()

            /**
             * Merged by name rather than replaced wholesale.
             *
             * NSE hands out its session across more than one response, so overwriting the
             * host's list each time meant a later response carrying a single cookie
             * silently dropped the ones priming had just collected — which shows up as a
             * 401, or as an HTML block page served with a 200.
             */
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                if (cookies.isEmpty()) return
                store.compute(keyFor(url)) { _, held ->
                    val merged = LinkedHashMap(held.orEmpty())
                    for (cookie in cookies) merged[cookie.name] = cookie
                    merged
                }
            }

            override fun loadForRequest(url: HttpUrl): List<Cookie> {
                val key = keyFor(url)
                val held = store[key] ?: return emptyList()
                val now = System.currentTimeMillis()
                // An expired cookie is worse than none: it is accepted and then rejected
                // downstream, which reads as a block rather than as a stale session.
                val live = held.filterValues { it.expiresAt > now }
                if (live.size != held.size) store[key] = live
                // Each cookie still decides for itself whether it belongs on this
                // request. The key groups a site's cookies; `matches` is what stops one
                // scoped to a single host leaking across the rest of the domain.
                return live.values.filter { it.matches(url) }
            }

            /**
             * Keyed on the site, not the host.
             *
             * A session primed at www.nseindia.com has to be sent to
             * nsearchives.nseindia.com, which serves the company list and gates on it
             * exactly the same way. Stripping "www." only made those two different keys,
             * so the archives request went out with no cookies at all and came back
             * looking like a block.
             *
             * Last two labels is the registrable domain for every host this app talks to.
             * It would over-group under a multi-part suffix like .co.in — and `matches`
             * above is what keeps that from mattering, since a cookie scoped to one host
             * is still refused on the others.
             */
            private fun keyFor(url: HttpUrl): String =
                url.host.split('.').takeLast(2).joinToString(".")

            override fun clear(site: String) {
                store.remove(site)
            }
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .cookieJar(SessionCookies())
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .build()
    }
}
