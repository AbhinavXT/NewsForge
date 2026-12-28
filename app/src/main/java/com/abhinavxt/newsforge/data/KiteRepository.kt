package com.abhinavxt.newsforge.data

import android.content.Context
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebStorage
import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.desk.PositionSnapshot
import com.abhinavxt.newsforge.core.desk.PositionSnapshots
import com.abhinavxt.newsforge.core.kite.Kite
import com.abhinavxt.newsforge.core.kite.KiteAlert
import com.abhinavxt.newsforge.core.kite.KiteCost
import com.abhinavxt.newsforge.core.kite.KiteFund
import com.abhinavxt.newsforge.core.kite.KitePosition
import com.abhinavxt.newsforge.core.kite.KiteQuote
import com.abhinavxt.newsforge.core.kite.KiteSip
import com.abhinavxt.newsforge.core.kite.LoginPrompt
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.quote.CandleInterval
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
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
    /** Money free to trade with; null when Zerodha did not say. */
    val free: Double? = null,
    val atMillis: Long,
    /** Positions closed today, at no shares; [positions] has the open ones. */
    val closed: List<KitePosition> = emptyList(),
)

/**
 * The reader's own Zerodha account, read directly with their own Kite Connect app's keys:
 * what they hold and traded, prices, and alerts kept on Zerodha's side. It cannot trade: no order call exists here.
 */
class KiteRepository(
    context: Context,
    private val holdings: HoldingsRepository,
    private val quotes: QuoteRepository,
    private val trading: TradingPreferences,
    /** Everything whose live price is worth streaming. */
    private val symbols: () -> Flow<Set<String>>,
    /** Told what the account is exposed to, after each successful read of it. */
    private val onPositions: suspend (PositionSnapshot) -> Unit,
    private val client: OkHttpClient = defaultClient(),
) {
    // Named for the program that first kept these keys here, so nobody has to type them again.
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

    private val alertState = MutableStateFlow<List<KiteAlert>?>(null)
    /** Alerts at Zerodha; null until asked for. */
    val alerts: StateFlow<List<KiteAlert>?> = alertState.asStateFlow()
    private val importState = MutableStateFlow<String?>(null)
    /** What the last import of trades did. */
    val imported: StateFlow<String?> = importState.asStateFlow()

    /** The day Zerodha last refused each paid feature: a free key has no live prices or history, and asking again only wastes requests. */
    @Volatile private var streamRefused = -1L
    @Volatile private var historyRefused = -1L
    @Volatile private var historyWorked = false
    /** Whether price history has been arriving from Zerodha, which is quick enough to fill a whole index. */
    val hasHistory: Boolean get() = historyWorked && historyRefused != today() && token() != null

    /** Whether today's login still holds; a day rolling over ends it without any request saying so. */
    fun checkLogin(): Boolean = (token() != null).also { loginState.value = it }

    val historyRefusedToday: Boolean get() = historyRefused == today()

    private val quoteTurn = Mutex()

    /** Last price, previous close and open interest for any number of "EXCHANGE:SYMBOL" keys; what went wrong, or null. Read-only. */
    suspend fun quotes(keys: List<String>, into: MutableMap<String, KiteQuote>): String? = attempt {
        for (batch in keys.chunked(QUOTE_KEYS)) {
            val path = "quote?" + batch.joinToString("&") { "i=" + java.net.URLEncoder.encode(it, "UTF-8") }
            // Zerodha answers one quote request a second.
            into += Kite.quotes(quoteTurn.withLock { delay(QUOTE_GAP_MS); get(path) })
        }
    }

    @Volatile private var futuresDay = -1L
    @Volatile private var futuresList = emptyMap<String, Map<String, String>>()

    /** Futures contracts by underlying and expiry, from Kite's public list, read once a day; empty when it could not be. */
    suspend fun futures(): Map<String, Map<String, String>> {
        if (futuresDay != today()) attempt {
            val read = Kite.futures(send(Request.Builder().url("$API/instruments/NFO")))
            if (read.isNotEmpty()) { futuresList = read; futuresDay = today() }
        }
        return futuresList
    }

    fun setKeys(key: String, secret: String) = prefs.edit().putString(API_KEY, key.filterNot(Char::isWhitespace)).putString(API_SECRET, secret.filterNot(Char::isWhitespace)).remove(TOKEN).apply().also { loginState.value = false; streamRefused = -1L; historyRefused = -1L; historyWorked = false }

    fun forget() {
        pause()
        prefs.edit().remove(API_KEY).remove(API_SECRET).remove(TOKEN).remove(TOKEN_DAY).apply()
        loginState.value = false
        accountState.value = null
        alertState.value = null
        importState.value = null
        // Zerodha's own login cookies, or the next login could carry on as the same account.
        CookieManager.getInstance().removeAllCookies(null)
        WebStorage.getInstance().deleteAllData()
        positionsReadAt = 0L
        scope.launch { onPositions(PositionSnapshot(System.currentTimeMillis(), emptyMap())) }
    }

    /** Zerodha ends every login early each morning, so one counts only until then. */
    private fun token(): String? = prefs.getString(TOKEN, null)?.takeIf { prefs.getLong(TOKEN_DAY, -1L) == loginDay() }

    /** Swaps the login page's one-time token for today's. Returns what went wrong, or null. */
    suspend fun finishLogin(requestToken: String): String? = attempt {
        val body = FormBody.Builder().add("api_key", apiKey).add("request_token", requestToken)
            .add("checksum", Kite.checksum(apiKey, requestToken, prefs.getString(API_SECRET, "").orEmpty())).build()
        val token = JSONObject(send(Request.Builder().url("$API/session/token").post(body))).getJSONObject("data").getString("access_token")
        prefs.edit().putString(TOKEN, token).putLong(TOKEN_DAY, loginDay()).apply()
        loginState.value = true
        goLive()
    }

    /** Reads the account again and copies the shares into the app's Holdings. Returns what went wrong, or null. */
    suspend fun refresh(): String? = attempt {
        loadAccount()
        readTrades()
    }

    /** [refresh] without importing today's trades into the journal. */
    suspend fun readAccount(): String? = attempt { loadAccount() }

    private suspend fun loadAccount() {
        val heldJson = get("portfolio/holdings")
        val positionsJson = get("portfolio/positions")
        val held = Kite.holdings(heldJson)
        val positions = Kite.positions(positionsJson)
        val closed = Kite.closedPositions(positionsJson)
        report(heldJson, positionsJson)
        // Funds are a separate permission at Zerodha; an account without it still has shares to show.
        val funds = optional { Kite.funds(get("mf/holdings")) }
        val sips = optional { Kite.sips(get("mf/sips")) }
        val free = optional { listOfNotNull(Kite.freeCash(get("user/margins"))) }.firstOrNull()
        accountState.value = KiteAccount(held, positions, funds, sips, free, System.currentTimeMillis(), closed)
        copyToHoldings(held)
    }

    @Volatile private var positionsReadAt = 0L

    /** The holdings and positions alone, for the background checks: at most every quarter hour while signed in. */
    suspend fun refreshPositions() {
        val now = System.currentTimeMillis()
        if (token() == null || now - positionsReadAt < POSITIONS_GAP_MS) return
        // A failed read is tried again sooner; [report] starts the full gap on success.
        positionsReadAt = now - POSITIONS_GAP_MS + POSITIONS_RETRY_MS
        attempt { report(get("portfolio/holdings"), get("portfolio/positions")) }?.let { Log.w(TAG, "positions were not read: $it") }
    }

    private suspend fun report(holdingsJson: String, positionsJson: String) {
        // Kite's own names say where a contract's underlying ends; its list is only fetched when one is held.
        val underlyings = if ("\"NFO\"" in positionsJson) futures().keys else emptySet()
        val snapshot = PositionSnapshots.fromKite(holdingsJson, positionsJson, System.currentTimeMillis(), underlyings) ?: return
        // Keys removed while this read was in flight: nothing of that account is stored again.
        if (!hasKeys) return
        try {
            onPositions(snapshot)
            positionsReadAt = System.currentTimeMillis()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "positions were not stored", e)
        }
    }

    /** Live quotes for [symbols] on NSE; those Zerodha will not price are left out, and all of them when it refuses. */
    suspend fun liveQuotes(symbols: List<String>, averageDailyVolume: suspend (String) -> Double?): List<DeskPayload> {
        if (token() == null || symbols.isEmpty()) return emptyList()
        val answered = HashMap<String, KiteQuote>()
        quotes(symbols.map { "NSE:$it" }, answered)?.let { Log.w(TAG, "quotes were not read: $it") }
        val now = System.currentTimeMillis()
        return answered.map { (key, q) -> key.removePrefix("NSE:").let { Kite.live(it, q, averageDailyVolume(it), now) } }
    }

    /** Once after each close, while the day's login lasts: Zerodha only ever lists the current day's trades. */
    suspend fun importAfterClose() {
        val now = System.currentTimeMillis()
        if (token() == null || MarketClock.phase(now) != MarketPhase.POST_CLOSE || prefs.getLong(IMPORTED_AT, 0L) > MarketClock.lastCloseMillis(now)) return
        attempt { readTrades() }?.let { Log.w(TAG, "trades were not read: $it") }
    }

    private val importing = Mutex()

    private suspend fun readTrades() = importing.withLock {
        val fills = Kite.fills(get("trades"))
        val day = today()
        val seen = if (prefs.getLong(SEEN_DAY, -1L) == day) prefs.getStringSet(SEEN_TRADES, emptySet()).orEmpty() else emptySet()
        val fresh = fills.filter { it.id !in seen }
        if (fresh.isNotEmpty()) {
            val charges = try { Kite.charges(post("charges/orders", Kite.chargesQuestion(fresh)), fresh) } catch (e: Exception) { if (e is CancellationException || token() == null) throw e else emptyMap() }
            val r = trading.addFills(fresh, charges)
            importState.value = listOfNotNull(
                "Journal: ${r.opened} new, ${r.closed} closed.",
                if (r.skipped > 0) "${r.skipped} ${if (r.skipped == 1) "sale" else "sales"} of shares bought earlier left out, because Zerodha does not say what they cost." else null,
                if (charges.isEmpty()) "Zerodha did not send the charges, so these results are before them." else null,
            ).joinToString(" ")
        }
        // Kept even when a trade is later deleted from the journal, so it does not come back.
        prefs.edit().putLong(SEEN_DAY, day).putStringSet(SEEN_TRADES, seen + fresh.map { it.id }).putLong(IMPORTED_AT, System.currentTimeMillis()).apply()
    }

    suspend fun loadAlerts(): String? = attempt { alertState.value = Kite.alerts(get("alerts")) }

    /** Zerodha itself tells the reader when the price gets there, even with this phone off. */
    suspend fun addAlert(symbol: String, above: Boolean, price: Double): String? = attempt {
        val form = FormBody.Builder().apply { Kite.alertForm(symbol, above, price).forEach { (k, v) -> add(k, v) } }.build()
        send(signed("alerts").post(form))
        alertState.value = Kite.alerts(get("alerts"))
    }

    suspend fun removeAlert(id: String): String? = attempt {
        send(signed("alerts?uuid=" + java.net.URLEncoder.encode(id, "UTF-8")).delete())
        alertState.value = alertState.value?.filterNot { it.id == id }
    }

    /** What this order would need, by product (CNC to keep, MIS for the day), and the money free now; null when Zerodha cannot say. Places nothing. */
    suspend fun cost(symbol: String, buy: Boolean, quantity: Int, price: Double): Pair<Double?, Map<String, KiteCost>>? {
        if (token() == null || quantity < 1) return null
        // Only shares already owned can be sold for delivery.
        val products = if (buy) listOf("CNC", "MIS") else listOf("MIS")
        var answer: Pair<Double?, Map<String, KiteCost>>? = null
        attempt {
            val costs = Kite.costs(post("margins/orders", Kite.costQuestion(symbol, buy, quantity, price, products)))
            if (costs.size == products.size) answer = Kite.freeCash(get("user/margins")) to products.zip(costs).toMap()
        }
        return answer
    }

    private val historyTurn = Mutex()

    /**
     * Price history from Zerodha, adjusted for splits; null when it has none to give this reader.
     * The day's own bar is left out until the close, because nothing would come back to finish it.
     */
    suspend fun history(symbol: String, interval: CandleInterval, days: Int): List<Candle>? {
        if (token() == null || historyRefused == today()) return null
        var bars: List<Candle>? = null
        val problem = attempt {
            val id = tokens()[symbol] ?: return@attempt
            val now = Instant.now().atZone(MarketClock.ZONE)
            val name = when (interval) { CandleInterval.DAY -> "day"; CandleInterval.FIVE_MINUTE -> "5minute"; CandleInterval.MINUTE -> "minute" }
            val path = "instruments/historical/$id/$name?from=${now.toLocalDate().minusDays(days.toLong())}+00:00:00&to=${now.toLocalDate()}+23:59:59"
            val json = historyTurn.withLock { delay(HISTORY_GAP_MS); try { get(path) } catch (e: KiteRefused) { historyRefused = today(); throw e } }
            historyWorked = true
            val open = interval == CandleInterval.DAY && MarketClock.phase(now.toInstant().toEpochMilli()) == MarketPhase.OPEN
            bars = Kite.candles(json).filterNot { open && Instant.ofEpochMilli(it.openTimeMillis).atZone(MarketClock.ZONE).toLocalDate() == now.toLocalDate() }
        }
        problem?.let { Log.w(TAG, "no history from Zerodha: $it") }
        return bars?.takeIf { it.isNotEmpty() }
    }

    /** Adds and updates what Zerodha holds, and removes what an earlier copy added and has since been sold. Typed-in holdings and notes stay. */
    private fun copyToHoldings(held: List<KitePosition>) = synchronized(holdings) {
        // Inside the writers' lock: what is read here is written back.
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
        if (!loginState.value || streamRefused == today() || live?.isActive == true) return
        live = scope.launch {
            symbols().distinctUntilChanged().debounce(1_000).collectLatest { wanted ->
                var wait = 2_000L
                while (true) {
                    if (MarketClock.phase(System.currentTimeMillis()) != MarketPhase.OPEN) { delay(60_000); continue }
                    val byToken = tokens().filterKeys { it in wanted }.entries.take(MAX_STREAMED).associate { (s, t) -> t to s }
                    if (byToken.isNotEmpty()) runCatching { stream(byToken).collect { wait = 2_000L; quotes.accept(it) } }.onFailure { if (it is CancellationException) throw it }
                    streamState.value = false
                    if (token() == null || streamRefused == today()) return@collectLatest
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
                // Refused either because the login ended or because a free key has no live prices; an ordinary request tells which.
                if (response?.code == 403) launch { attempt { get("user/profile"); streamRefused = today() } }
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

    private fun signed(path: String) = Request.Builder().url("$API/$path").header("Authorization", "token $apiKey:${token() ?: throw IOException(LOGIN_AGAIN)}")

    private fun get(path: String): String = send(signed(path))

    private fun post(path: String, json: String): String = send(signed(path).post(json.toRequestBody("application/json".toMediaType())))

    /** Signed in, but this key may not use that feature. */
    private class KiteRefused(message: String) : IOException(message)

    private fun send(request: Request.Builder): String = client.newCall(request.header("X-Kite-Version", "3").build()).execute().use { r ->
        val text = r.body.string()
        if (r.isSuccessful) return text
        val error = runCatching { JSONObject(text) }.getOrNull()
        val message = error?.optString("message")?.ifBlank { null }
        if (r.code == 403 && r.request.url.encodedPath != "/session/token") {
            // A free key is refused paid features with the same code as an ended login.
            if (error?.optString("error_type") == "PermissionException") throw KiteRefused(message ?: "Your Kite plan does not include this")
            signedOut()
            throw IOException(LOGIN_AGAIN)
        }
        // The login page already accepted the key, so the secret is what does not match.
        if (message?.contains("checksum", ignoreCase = true) == true) throw IOException(WRONG_SECRET)
        throw IOException(message ?: "Zerodha answered ${r.code}")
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

    private fun loginDay() = LoginPrompt.loginDay(System.currentTimeMillis())

    private fun today() = Instant.now().atZone(MarketClock.ZONE).toLocalDate().toEpochDay()

    private companion object {
        const val TAG = "Kite"
        const val API = "https://api.kite.trade"
        const val API_KEY = "api_key"
        const val API_SECRET = "api_secret"
        const val TOKEN = "kite_token"
        const val TOKEN_DAY = "kite_token_day"
        const val COPIED = "copied_symbols"
        const val SEEN_DAY = "seen_trades_day"
        const val SEEN_TRADES = "seen_trades"
        const val IMPORTED_AT = "trades_read_at"

        /** Zerodha answers three history requests a second. */
        const val HISTORY_GAP_MS = 350L
        const val QUOTE_GAP_MS = 1_000L
        const val QUOTE_KEYS = 500
        const val WRONG_SECRET = "Zerodha says the API secret does not match this API key. On the Zerodha screen, tap “Remove my Kite keys”, then copy both again from the same app on developers.kite.trade."
        const val LOGIN_AGAIN = "Zerodha signed you out. Log in again."
        const val MAX_STREAMED = 500
        const val POSITIONS_GAP_MS = 15L * 60 * 1000
        const val POSITIONS_RETRY_MS = 2L * 60 * 1000
        const val WEEK_MS = 7L * 24 * 60 * 60 * 1000

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(18, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .build()
    }
}
