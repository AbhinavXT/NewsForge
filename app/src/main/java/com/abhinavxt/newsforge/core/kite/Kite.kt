package com.abhinavxt.newsforge.core.kite

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.quote.NseSymbolQuotes
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.ta.ChartStudies
import com.abhinavxt.newsforge.core.ta.StudyContext
import org.json.JSONArray
import org.json.JSONObject
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/** Something held at Zerodha: a delivery holding, or an open position when [product] is set. */
data class KitePosition(val symbol: String, val quantity: Int, val averagePrice: Double, val lastPrice: Double, val product: String? = null, val pnl: Double, val exchange: String? = null,
    /** A position's P&L since the previous close, or since it was opened today; null when Zerodha did not say. */
    val m2m: Double? = null,
    /** Units of the underlying in one of [quantity]: 1 for shares, more in currency and commodity contracts. */
    val multiplier: Double = 1.0,
) {
    val value: Double get() = quantity * lastPrice
}

data class KiteFund(val name: String, val units: Double, val averageNav: Double, val nav: Double) {
    val value: Double get() = units * nav
}

data class KiteSip(val fund: String, val amount: Double, val next: LocalDate?, val frequency: String, val active: Boolean)

/** One order's fill today, on NSE or BSE. */
data class KiteFill(val id: String, val orderId: String, val symbol: String, val exchange: String, val buy: Boolean, val quantity: Int, val price: Double, val product: String, val atMillis: Long)

/** A price alert Zerodha keeps on its own servers. */
data class KiteAlert(val id: String, val symbol: String, val above: Boolean, val price: Double, val active: Boolean, val fired: Int)

/** What an order would take from the account: the money blocked, and the fees. */
data class KiteCost(val needed: Double, val charges: Double)

/** One instrument from the quote call; [openInterest] is in shares, futures only. */
data class KiteQuote(
    val last: Double, val previousClose: Double?, val openInterest: Long?, val lastTradeMillis: Long?,
    val vwap: Double? = null, val volume: Long? = null, val open: Double? = null, val high: Double? = null, val low: Double? = null,
)

/** Where a trailing stop would sit now. */
data class TrailingStop(val price: Double, val belowPercent: Double)

/** Zerodha's Kite Connect formats. Nothing here places, changes or cancels an order. */
object Kite {

    /** Proof that this app holds the secret, which itself is never sent. */
    fun checksum(apiKey: String, requestToken: String, secret: String): String =
        MessageDigest.getInstance("SHA-256").digest((apiKey + requestToken + secret).toByteArray()).joinToString("") { "%02x".format(it) }

    fun holdings(json: String): List<KitePosition> = rows(JSONObject(json).optJSONArray("data")).mapNotNull { o ->
        // Shares bought yesterday are yours but not yet settled.
        val shares = o.optInt("quantity") + o.optInt("t1_quantity")
        if (shares == 0) null else KitePosition(o.getString("tradingsymbol"), shares, o.optDouble("average_price", 0.0), o.optDouble("last_price", 0.0), pnl = o.optDouble("pnl", 0.0))
    }

    /** The positions still open. */
    fun positions(json: String): List<KitePosition> = net(json).mapNotNull { o -> if (o.optInt("quantity") == 0) null else position(o) }

    /** The positions closed today: Zerodha keeps them in the list at no shares, with what they made. */
    fun closedPositions(json: String): List<KitePosition> = net(json).mapNotNull { o -> if (o.has("quantity") && o.optInt("quantity") == 0) position(o) else null }

    // The `net` list, not `day`: `day` holds today's trades alone, so it values a position carried overnight as if opened today.
    private fun net(json: String): List<JSONObject> = rows(JSONObject(json).optJSONObject("data")?.optJSONArray("net"))

    private fun position(o: JSONObject) = KitePosition(
        o.getString("tradingsymbol"), o.getInt("quantity"), o.optDouble("average_price", 0.0), o.optDouble("last_price", 0.0),
        o.optString("product"), o.optDouble("pnl", 0.0), o.optString("exchange"), o.optDouble("m2m").takeIf { !it.isNaN() },
        o.optDouble("multiplier").takeIf { it > 0 } ?: 1.0,
    )

    fun funds(json: String): List<KiteFund> = rows(JSONObject(json).optJSONArray("data")).map { o ->
        KiteFund(o.optString("fund"), o.optDouble("quantity", 0.0), o.optDouble("average_price", 0.0), o.optDouble("last_price", 0.0))
    }

    fun sips(json: String): List<KiteSip> = rows(JSONObject(json).optJSONArray("data")).map { o ->
        KiteSip(
            o.optString("fund"), o.optDouble("instalment_amount", 0.0),
            runCatching { LocalDate.parse(o.optString("next_instalment").take(10)) }.getOrNull(),
            o.optString("frequency"), o.optString("status").equals("ACTIVE", ignoreCase = true),
        )
    }.sortedWith(compareBy(nullsLast()) { it.next })

    /** Today's share trades. Futures, options, currency and commodities are left out: the journal counts shares. */
    fun fills(json: String): List<KiteFill> = rows(JSONObject(json).optJSONArray("data")).mapNotNull { o ->
        val exchange = o.optString("exchange")
        val quantity = o.optInt("quantity")
        val price = o.optDouble("average_price", 0.0)
        val at = runCatching { LocalDateTime.parse(o.getString("fill_timestamp").replace(' ', 'T')) }.getOrNull()
        if (exchange != "NSE" && exchange != "BSE" || quantity <= 0 || price <= 0 || at == null) return@mapNotNull null
        KiteFill(
            // A trade's number is only unique within its exchange.
            exchange + o.getString("trade_id"), o.getString("order_id"), o.getString("tradingsymbol"), exchange, o.optString("transaction_type") == "BUY",
            quantity, price, o.optString("product"), at.atZone(MarketClock.ZONE).toInstant().toEpochMilli(),
        )
    }

    /** Money free for shares; null when the answer has none. */
    fun freeCash(json: String): Double? = JSONObject(json).optJSONObject("data")?.optJSONObject("equity")?.optDouble("net")?.takeIf { !it.isNaN() }

    /** Alerts on one share's last price against a fixed level; other kinds made in Kite itself are left alone. */
    fun alerts(json: String): List<KiteAlert> = rows(JSONObject(json).optJSONArray("data")).mapNotNull { o ->
        val operator = o.optString("operator")
        if (o.optString("type") != "simple" || o.optString("rhs_type") != "constant" || o.optString("lhs_attribute") != LAST_PRICE || operator.take(1) !in ABOVE_BELOW || o.optString("status") == "deleted") null
        else KiteAlert(o.getString("uuid"), o.optString("lhs_tradingsymbol"), operator.startsWith(">"), o.optDouble("rhs_constant", 0.0), o.optString("status") == "enabled", o.optInt("alert_count"))
    }

    fun alertForm(symbol: String, above: Boolean, price: Double): Map<String, String> {
        val level = BigDecimal.valueOf(price).toPlainString()
        return mapOf(
            "name" to "$symbol ${if (above) "above" else "below"} $level", "type" to "simple", "lhs_exchange" to "NSE", "lhs_tradingsymbol" to symbol,
            "lhs_attribute" to LAST_PRICE, "operator" to if (above) ">=" else "<=", "rhs_type" to "constant", "rhs_constant" to level,
        )
    }

    /** Price history, oldest first; a bar that cannot be read is left out. */
    fun candles(json: String): List<Candle> {
        val list = JSONObject(json).optJSONObject("data")?.optJSONArray("candles") ?: return emptyList()
        return (0 until list.length()).mapNotNull { i ->
            val c = list.optJSONArray(i)?.takeIf { it.length() >= 6 } ?: return@mapNotNull null
            val at = runCatching { OffsetDateTime.parse(c.getString(0), CANDLE_TIME).toInstant().toEpochMilli() }.getOrNull() ?: return@mapNotNull null
            Candle(at, c.optDouble(1), c.optDouble(2), c.optDouble(3), c.optDouble(4), c.optDouble(5)).takeIf { it.close > 0 }
        }.sortedBy { it.openTimeMillis }
    }

    /** The quote call's answer by "EXCHANGE:SYMBOL"; one without a price is left out. */
    fun quotes(json: String): Map<String, KiteQuote> {
        val data = JSONObject(json).optJSONObject("data") ?: return emptyMap()
        return data.keys().asSequence().mapNotNull { key ->
            val o = data.optJSONObject(key) ?: return@mapNotNull null
            val last = o.optDouble("last_price", 0.0).takeIf { it > 0 } ?: return@mapNotNull null
            val traded = runCatching { LocalDateTime.parse(o.getString("last_trade_time").replace(' ', 'T')) }.getOrNull()
            key to KiteQuote(
                last,
                o.optJSONObject("ohlc")?.optDouble("close", 0.0)?.takeIf { it > 0 },
                if (o.has("oi") && !o.isNull("oi")) o.optDouble("oi").takeIf { !it.isNaN() }?.toLong() else null,
                traded?.atZone(MarketClock.ZONE)?.toInstant()?.toEpochMilli(),
                vwap = positive(o, "average_price"),
                volume = positive(o, "volume")?.toLong(),
                open = positive(o.optJSONObject("ohlc"), "open"),
                high = positive(o.optJSONObject("ohlc"), "high"),
                low = positive(o.optJSONObject("ohlc"), "low"),
            )
        }.toMap()
    }

    /** Zerodha sends zero for what it does not know. */
    private fun positive(o: JSONObject?, key: String): Double? = o?.optDouble(key, 0.0)?.takeIf { it > 0 }

    /** A quote-call answer as the app's quote. Stamped now, unless the share has not traded today. */
    fun live(symbol: String, q: KiteQuote, averageDailyVolume: Double?, nowMillis: Long): DeskPayload {
        fun day(millis: Long) = java.time.Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()
        return DeskPayload(
            symbol = symbol,
            kind = DeskPayload.KIND_QUOTE,
            timestampMillis = q.lastTradeMillis?.takeIf { day(it) != day(nowMillis) } ?: nowMillis,
            ltp = q.last,
            previousClose = q.previousClose,
            vwap = q.vwap,
            dayOpen = q.open,
            dayHigh = q.high,
            dayLow = q.low,
            volume = q.volume,
            relativeVolume = NseSymbolQuotes.relativeVolume(q.volume, averageDailyVolume, nowMillis),
        )
    }

    /** Futures contracts from Kite's NFO instrument list: underlying, then expiry date, to trading symbol. */
    fun futures(csv: String): Map<String, Map<String, String>> {
        val lines = csv.lineSequence().iterator()
        if (!lines.hasNext()) return emptyMap()
        val header = lines.next().trim().split(',')
        val symbol = header.indexOf("tradingsymbol")
        val name = header.indexOf("name")
        val expiry = header.indexOf("expiry")
        val type = header.indexOf("instrument_type")
        if (listOf(symbol, name, expiry, type).any { it < 0 }) return emptyMap()
        val out = HashMap<String, HashMap<String, String>>()
        for (line in lines) {
            val f = line.trim().split(',')
            if (f.size != header.size || f[type] != "FUT") continue
            out.getOrPut(f[name].trim('"')) { HashMap() }[f[expiry]] = f[symbol]
        }
        return out
    }

    /** One order described once per product, so their costs can be compared in a single question. Nothing is placed. */
    fun costQuestion(symbol: String, buy: Boolean, quantity: Int, price: Double, products: List<String>): String = JSONArray(
        products.map { product ->
            JSONObject().put("exchange", "NSE").put("tradingsymbol", symbol).put("transaction_type", if (buy) "BUY" else "SELL").put("variety", "regular")
                .put("product", product).put("order_type", "LIMIT").put("quantity", quantity).put("price", price).put("trigger_price", 0)
        },
    ).toString()

    /** One cost per order asked about, in the same order. */
    fun costs(json: String): List<KiteCost> = rows(JSONObject(json).optJSONArray("data")).map { o ->
        KiteCost(o.optDouble("total", 0.0), o.optJSONObject("charges")?.optDouble("total", 0.0) ?: 0.0)
    }

    /** The day's orders in [fills], for Zerodha to say what each one was charged; [orders] gives the same sequence. */
    fun chargesQuestion(fills: List<KiteFill>): String = JSONArray(
        orders(fills).map { (id, parts) ->
            val f = parts.first()
            val shares = parts.sumOf { it.quantity }
            JSONObject().put("order_id", id).put("exchange", f.exchange).put("tradingsymbol", f.symbol).put("transaction_type", if (f.buy) "BUY" else "SELL").put("variety", "regular")
                .put("product", f.product).put("order_type", "MARKET").put("quantity", shares).put("average_price", parts.sumOf { it.quantity * it.price } / shares)
        },
    ).toString()

    /** Charges by order number; empty when the answers do not line up with the orders. */
    fun charges(json: String, fills: List<KiteFill>): Map<String, Double> {
        val answers = rows(JSONObject(json).optJSONArray("data"))
        val asked = orders(fills)
        if (answers.size != asked.size) return emptyMap()
        return asked.zip(answers).mapNotNull { (order, o) -> o.optJSONObject("charges")?.optDouble("total")?.takeIf { !it.isNaN() }?.let { order.first to it } }.toMap()
    }

    private fun orders(fills: List<KiteFill>) = fills.groupBy { it.orderId }.toList()

    private const val LAST_PRICE = "LastTradedPrice"
    private val ABOVE_BELOW = setOf(">", "<")

    /** Kite writes the offset as +0530, which the standard reader refuses. */
    private val CANDLE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssZ")

    private fun rows(a: JSONArray?): List<JSONObject> = if (a == null) emptyList() else (0 until a.length()).mapNotNull(a::optJSONObject)

    /** Kite's own number for each NSE share, from its public instrument list. */
    fun tokens(csv: String): Map<String, Int> {
        val lines = csv.lineSequence().iterator()
        if (!lines.hasNext()) return emptyMap()
        val header = lines.next().trim().split(',')
        val token = header.indexOf("instrument_token")
        val symbol = header.indexOf("tradingsymbol")
        val type = header.indexOf("instrument_type")
        val segment = header.indexOf("segment")
        if (listOf(token, symbol, type, segment).any { it < 0 }) return emptyMap()
        return lines.asSequence().mapNotNull { line ->
            // Counted from the end past the name, which may hold a comma inside quotes.
            val f = line.trim().split(',')
            val shift = f.size - header.size
            if (shift < 0 || f[type + shift] != "EQ" || f[segment + shift] != "NSE") null else f[token].toIntOrNull()?.let { f[symbol] to it }
        }.toMap()
    }

    fun subscribe(tokens: Collection<Int>): List<String> = JSONArray(tokens).let { list ->
        listOf(JSONObject().put("a", "subscribe").put("v", list), JSONObject().put("a", "mode").put("v", JSONArray().put("quote").put(list))).map(JSONObject::toString)
    }

    /** One message from the live stream: a count, then that many length-prefixed packets, big-endian, prices in paise. */
    fun ticks(message: ByteArray, symbols: Map<Int, String>, nowMillis: Long): List<DeskPayload> {
        // A single byte is only a heartbeat.
        if (message.size < 4) return emptyList()
        val b = ByteBuffer.wrap(message)
        val out = ArrayList<DeskPayload>()
        repeat(b.short.toInt()) {
            if (b.remaining() < 2) return out
            val length = b.short.toInt()
            if (length < 8 || length > b.remaining()) return out
            val at = b.position()
            fun price(offset: Int) = b.getInt(at + offset) / 100.0
            symbols[b.getInt(at)]?.takeIf { length >= 44 }?.let { symbol ->
                out += DeskPayload(
                    symbol = symbol, kind = DeskPayload.KIND_QUOTE, timestampMillis = nowMillis, ltp = price(4), vwap = price(12), volume = b.getInt(at + 16).toLong(),
                    dayOpen = price(28), dayHigh = price(32), dayLow = price(36), previousClose = price(40),
                )
            }
            b.position(at + length)
        }
        return out
    }

    /**
     * Three ATRs under the highest price of the last 22 sessions, never lowered while the trend lasts.
     * A holding's buying dates are not in Kite's answer, so it trails the recent high, not the high since entry.
     */
    fun trailingStop(bars: List<Candle>, last: Double): TrailingStop? {
        if (bars.size < 45 || last <= 0) return null
        val stop = ChartStudies.trailingStop(StudyContext(bars, intraday = false), 22).last()
        return if (stop.isNaN()) null else TrailingStop(stop, (last - stop) / last * 100)
    }
}
