package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.desk.DeskBrief
import com.abhinavxt.newsforge.core.desk.DeskLogResult
import com.abhinavxt.newsforge.core.desk.Dossier
import com.abhinavxt.newsforge.data.net.TickerForgeJson
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.UnknownServiceException
import java.util.Locale
import java.util.concurrent.TimeUnit

/** An answer from the desk, or why there is none. */
sealed interface DeskAnswer<out T> {
    data class Ok<T>(val value: T) : DeskAnswer<T>

    /** [message] is written for the reader, not a log. */
    data class Failed(val message: String, val status: Int = 0) : DeskAnswer<Nothing>

    /** No URL or token saved: not an error, just a desk not connected this way. */
    data object NotConfigured : DeskAnswer<Nothing>
}

/**
 * The phone's direct line to TickerForge's API (`python -m app.cli bridge`).
 *
 * ntfy stays the push channel. This is for questions: open a company and the desk answers
 * with everything it knows about it, in one request instead of a command, a wait and a
 * poll. Reachable over a private network — `tailscale serve` gives the Mac an HTTPS name
 * with a real certificate, which is why plain HTTP is not supported here.
 */
class TickerForgeApi(
    private val preferences: DeskPreferences,
    /** TickerForge inside this app, asked when no other desk's address is saved. */
    private val local: TickerForge? = null,
    private val client: OkHttpClient = defaultClient(),
) {

    val isConfigured: Boolean get() = preferences.isApiConfigured || local?.loggedInToday == true

    suspend fun health(url: String = preferences.apiUrl, token: String = preferences.apiToken): String {
        val result = call(url, token, "GET", "nf/health") { it }
        return when (result) {
            is DeskAnswer.Ok -> {
                val session = runCatching {
                    org.json.JSONObject(result.value).optBoolean("session")
                }.getOrDefault(false)
                if (session) "Connected · Kite session live" else "Connected · desk has no Kite session today"
            }
            is DeskAnswer.Failed -> result.message
            DeskAnswer.NotConfigured -> "Enter the address and token first"
        }
    }

    suspend fun dossier(symbol: String): DeskAnswer<Dossier> =
        call(path = "nf/symbol/${symbol.trim().uppercase(Locale.US)}") { TickerForgeJson.dossier(it) }

    suspend fun brief(): DeskAnswer<DeskBrief> = call(path = "nf/brief") { TickerForgeJson.brief(it) }

    /** Raw, because it is stored verbatim as a `quotes` payload; see DeskRepository.storeApiQuotes. */
    suspend fun quotes(symbols: Collection<String>): DeskAnswer<String> {
        if (symbols.isEmpty()) return DeskAnswer.Ok("")
        return call(path = "nf/quotes", query = mapOf("symbols" to symbols.joinToString(","))) { it }
    }

    suspend fun addAlert(symbol: String, condition: String): DeskAnswer<String> =
        call(method = "POST", path = "nf/alerts",
             query = mapOf("symbol" to symbol, "cond" to condition)) {
            org.json.JSONObject(it).optString("label")
        }

    suspend fun removeAlert(id: Long): DeskAnswer<Unit> =
        call(method = "DELETE", path = "nf/alerts/$id") { }

    suspend fun logTrade(
        symbol: String,
        long: Boolean,
        entry: Double,
        stop: Double?,
        quantity: Int,
        target: Double? = null,
        tag: String? = null,
    ): DeskAnswer<DeskLogResult> = call(
        method = "POST",
        path = "nf/journal",
        query = buildMap {
            put("symbol", symbol)
            put("side", if (long) "long" else "short")
            put("entry", entry.toString())
            put("qty", quantity.toString())
            stop?.let { put("stop", it.toString()) }
            target?.let { put("target", it.toString()) }
            tag?.takeIf { it.isNotBlank() }?.let { put("tag", it) }
        },
    ) { TickerForgeJson.logResult(it) }

    private suspend fun <T> call(
        url: String = preferences.apiUrl,
        token: String = preferences.apiToken,
        method: String = "GET",
        path: String,
        query: Map<String, String> = emptyMap(),
        parse: (String) -> T,
    ): DeskAnswer<T> = withContext(Dispatchers.IO) {
        val here = local?.takeIf { (url.isBlank() || token.isBlank()) && it.loggedInToday }
        if (here == null && (url.isBlank() || token.isBlank())) return@withContext DeskAnswer.NotConfigured
        here?.start()?.let { return@withContext DeskAnswer.Failed(it) }
        val base = (if (here != null) TickerForge.URL else url).trim().trimEnd('/').toHttpUrlOrNull()
            ?: return@withContext DeskAnswer.Failed("That address is not a URL")
        val target: HttpUrl = base.newBuilder().addPathSegments(path).apply {
            query.forEach { (k, v) -> addQueryParameter(k, v) }
        }.build()
        val request = Request.Builder()
            .url(target)
            .header("Authorization", "Bearer ${here?.key ?: token.trim()}")
            .header("Accept", "application/json")
            .method(method, if (method == "GET" || method == "DELETE") null else ByteArray(0).toRequestBody())
            .build()
        try {
            client.newCall(request).execute().use { response ->
                val text = response.body.string()
                if (!response.isSuccessful) {
                    val detail = TickerForgeJson.detail(text)
                    val message = when (response.code) {
                        401 -> detail?.takeIf { "token" !in it.lowercase() }?.let { "Desk: $it" }
                            ?: "The desk refused the token"
                        404 -> detail ?: "Not found on the desk"
                        503 -> "The desk API has no token set (NF_API_TOKEN)"
                        else -> detail ?: "Desk answered HTTP ${response.code}"
                    }
                    return@withContext DeskAnswer.Failed(message, response.code)
                }
                DeskAnswer.Ok(parse(text))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: UnknownServiceException) {
            // Android refuses cleartext by default, and that is right for a line that
            // carries your positions. Say what to do rather than what went wrong.
            DeskAnswer.Failed("Use the https:// address from `tailscale serve`, not http://")
        } catch (e: org.json.JSONException) {
            DeskAnswer.Failed("The desk sent something this app cannot read")
        } catch (e: Exception) {
            DeskAnswer.Failed(e.message?.let { "Could not reach the desk: $it" } ?: "Could not reach the desk")
        }
    }

    companion object {
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            // The dossier runs a dozen sections on the desk with a 12-second budget.
            .readTimeout(18, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }
}
