package com.abhinavxt.newsforge.data

import android.content.Context
import android.util.Log
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.kite.Kite
import com.abhinavxt.newsforge.core.kite.KiteFund
import com.abhinavxt.newsforge.core.kite.KitePosition
import com.abhinavxt.newsforge.core.kite.KiteSip
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.research.Holding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class KiteAccount(
    val holdings: List<KitePosition> = emptyList(),
    val positions: List<KitePosition> = emptyList(),
    val funds: List<KiteFund> = emptyList(),
    val sips: List<KiteSip> = emptyList(),
    val atMillis: Long,
)

/**
 * The reader's own Zerodha account, read directly with their own Kite Connect app's keys:
 * what they hold, and live prices while the app is open. It cannot trade: no order call exists here.
 */
class KiteRepository(
    context: Context,
    private val holdings: HoldingsRepository,
    private val quotes: QuoteRepository,
    /** Everything whose live price is worth streaming. */
    private val symbols: () -> Flow<Set<String>>,
    private val client: OkHttpClient = TickerForgeApi.defaultClient(),
) {
    // The file the embedded TickerForge kept the same keys in, so nobody has to type them again.
    private val prefs = context.applicationContext.getSharedPreferences("tickerforge", Context.MODE_PRIVATE)
    private val tokenFile = File(context.cacheDir, "kite-instruments.csv")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var live: Job? = null

    val apiKey: String get() = prefs.getString(API_KEY, "").orEmpty()
    val hasKeys: Boolean get() = apiKey.isNotBlank() && !prefs.getString(API_SECRET, null).isNullOrBlank()

    private val loginState = MutableStateFlow(token() != null)
    val loggedIn: StateFlow<Boolean> = loginState.asStateFlow()
    private val accountState = MutableStateFlow<KiteAccount?>(null)
    val account: StateFlow<KiteAccount?> = accountState.asStateFlow()
    private val streamState = MutableStateFlow(false)
    val streaming: StateFlow<Boolean> = streamState.asStateFlow()

    fun setKeys(key: String, secret: String) = prefs.edit().putString(API_KEY, key.trim()).putString(API_SECRET, secret.trim()).remove(TOKEN).apply().also { loginState.value = false }

    fun forget() {
        pause()
        prefs.edit().remove(API_KEY).remove(API_SECRET).remove(TOKEN).remove(TOKEN_DAY).apply()
        loginState.value = false
        accountState.value = null
    }

    val loginUrl: String get() = "https://kite.zerodha.com/connect/login?v=3&api_key=$apiKey"

    /** Zerodha ends every login early each morning, so one counts only for its own day. */
    private fun token(): String? = prefs.getString(TOKEN, null)?.takeIf { prefs.getLong(TOKEN_DAY, -1L) == today() }

    /** Swaps the login page's one-time token for today's. Returns what went wrong, or null. */
    suspend fun finishLogin(requestToken: String): String? = attempt {
        val body = FormBody.Builder().add("api_key", apiKey).add("request_token", requestToken)
            .add("checksum", Kite.checksum(apiKey, requestToken, prefs.getString(API_SECRET, "").orEmpty())).build()
        val token = JSONObject(send(Request.Builder().url("$API/session/token").post(body))).getJSONObject("data").getString("access_token")
        prefs.edit().putString(TOKEN, token).putLong(TOKEN_DAY, today()).apply()
        loginState.value = true
        goLive()
    }

    /** Reads the account again and copies the shares into the app's Holdings. Returns what went wrong, or null. */
    suspend fun refresh(): String? = attempt {
        val held = Kite.holdings(get("portfolio/holdings"))
        val positions = Kite.positions(get("portfolio/positions"))
        // Funds are a separate permission at Zerodha; an account without it still has shares to show.
        val funds = optional { Kite.funds(get("mf/holdings")) }
        val sips = optional { Kite.sips(get("mf/sips")) }
        accountState.value = KiteAccount(held, positions, funds, sips, System.currentTimeMillis())
        copyToHoldings(held)
    }

    /** Adds and updates what Zerodha holds, and removes what an earlier copy added and has since been sold. Typed-in holdings and notes stay. */
    private fun copyToHoldings(held: List<KitePosition>) {
        val mine = holdings.holdings.value.associateBy { it.symbol }
        val added = prefs.getStringSet(COPIED, emptySet()).orEmpty()
        for (h in held) holdings.upsert((mine[h.symbol] ?: Holding(h.symbol)).copy(quantity = h.quantity.toDouble(), averagePrice = h.averagePrice.takeIf { it > 0 }))
        val now = held.map { it.symbol }.toSet()
        // One with a written reason is kept, without shares: the note is the reader's, not Zerodha's.
        for (s in added - now) mine[s]?.let { if (it.reasonText == null) holdings.remove(s) else holdings.upsert(it.copy(quantity = null, averagePrice = null)) }
        prefs.edit().putStringSet(COPIED, now.filter { it in added || it !in mine }.toSet()).apply()
    }

    /** Streams prices while the app is on screen and the market is open. Safe to call again. */
    @OptIn(kotlinx.coroutines.FlowPreview::class)
    @Synchronized
    fun goLive() {
        loginState.value = token() != null
        if (!loginState.value || live?.isActive == true) return
        live = scope.launch {
            symbols().distinctUntilChanged().debounce(1_000).collectLatest { wanted ->
                var wait = 2_000L
                while (true) {
                    if (MarketClock.phase(System.currentTimeMillis()) != MarketPhase.OPEN) { delay(60_000); continue }
                    val byToken = tokens().filterKeys { it in wanted }.entries.take(MAX_STREAMED).associate { (s, t) -> t to s }
                    if (byToken.isNotEmpty()) runCatching { stream(byToken).collect { wait = 2_000L; quotes.accept(it) } }.onFailure { if (it is CancellationException) throw it }
                    streamState.value = false
                    if (token() == null) return@collectLatest
                    delay(wait)
                    wait = (wait * 2).coerceAtMost(60_000L)
                }
            }
        }
    }

    @Synchronized
    fun pause() {
        live?.cancel()
        live = null
        streamState.value = false
    }

    /** Prices as they arrive, gathered into one batch a second so the screens are not redrawn for every trade. */
    private fun stream(symbols: Map<Int, String>): Flow<List<DeskPayload>> = callbackFlow {
        val latest = ConcurrentHashMap<String, DeskPayload>()
        val request = Request.Builder().url("https://ws.kite.trade?api_key=$apiKey&access_token=${token()}").build()
        val socket = streamClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Kite.subscribe(symbols.keys).forEach(webSocket::send)
                streamState.value = true
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) =
                Kite.ticks(bytes.toByteArray(), symbols, System.currentTimeMillis()).forEach { latest[it.symbol] = it }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) { close() }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (response?.code == 403) signedOut()
                // The address carries the login, so only the kind of failure is logged.
                Log.w(TAG, "live prices stopped: ${t.javaClass.simpleName} ${response?.code ?: ""}")
                close()
            }
        })
        val flush = launch {
            while (true) {
                delay(1_000)
                val batch = latest.keys.mapNotNull(latest::remove)
                if (batch.isNotEmpty()) send(batch)
            }
        }
        awaitClose { flush.cancel(); socket.cancel() }
    }

    private val streamClient by lazy { client.newBuilder().readTimeout(0, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS).pingInterval(20, TimeUnit.SECONDS).build() }

    /** Kite's number for each share: a public list, read once a week. */
    private fun tokens(): Map<String, Int> {
        if (!tokenFile.exists() || System.currentTimeMillis() - tokenFile.lastModified() > WEEK_MS) {
            runCatching {
                val csv = send(Request.Builder().url("$API/instruments/NSE"))
                if (Kite.tokens(csv).size > 500) tokenFile.writeText(csv)
            }
        }
        return if (tokenFile.exists()) Kite.tokens(tokenFile.readText()) else emptyMap()
    }

    private fun get(path: String): String = send(Request.Builder().url("$API/$path").header("Authorization", "token $apiKey:${token() ?: throw IOException(LOGIN_AGAIN)}"))

    private fun send(request: Request.Builder): String = client.newCall(request.header("X-Kite-Version", "3").build()).execute().use { r ->
        val text = r.body.string()
        if (r.isSuccessful) return text
        if (r.code == 403 && r.request.url.encodedPath != "/session/token") { signedOut(); throw IOException(LOGIN_AGAIN) }
        throw IOException(runCatching { JSONObject(text).getString("message") }.getOrNull() ?: "Zerodha answered ${r.code}")
    }

    private fun signedOut() {
        prefs.edit().remove(TOKEN).apply()
        loginState.value = false
    }

    private fun <T> optional(block: () -> List<T>): List<T> = try { block() } catch (e: Exception) { if (loginState.value) emptyList() else throw e }

    private suspend fun attempt(block: suspend () -> Unit): String? = withContext(Dispatchers.IO) {
        try {
            block()
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: IOException) {
            e.message ?: "Could not reach Zerodha"
        } catch (e: org.json.JSONException) {
            "Zerodha sent something this app could not read"
        }
    }

    private fun today() = Instant.now().atZone(MarketClock.ZONE).toLocalDate().toEpochDay()

    private companion object {
        const val TAG = "Kite"
        const val API = "https://api.kite.trade"
        const val API_KEY = "api_key"
        const val API_SECRET = "api_secret"
        const val TOKEN = "kite_token"
        const val TOKEN_DAY = "kite_token_day"
        const val COPIED = "copied_symbols"
        const val LOGIN_AGAIN = "Zerodha signed you out. Log in again."
        const val MAX_STREAMED = 500
        const val WEEK_MS = 7L * 24 * 60 * 60 * 1000
    }
}
