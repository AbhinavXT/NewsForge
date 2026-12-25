package com.abhinavxt.newsforge.core.market

import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.LocalDate
import java.util.Locale

/**
 * Yesterday's derivatives positioning, from NSE's end-of-day archive files.
 *
 * Open interest is how many futures contracts are still held open. Read with the price,
 * its change says who did the trading: new longs, new shorts, shorts buying back or longs
 * giving up. That is the one thing the price chart alone cannot show.
 */
enum class OiBuildUp(val label: String, val meaning: String, val bullish: Boolean) {
    LONG_BUILD_UP("Long build-up", "Price up, open interest up: fresh buying.", true),
    SHORT_COVERING("Short covering", "Price up, open interest down: shorts buying back. Often short-lived.", true),
    SHORT_BUILD_UP("Short build-up", "Price down, open interest up: fresh selling.", false),
    LONG_UNWINDING("Long unwinding", "Price down, open interest down: buyers getting out.", false),
}

/** One underlying's futures across every expiry. */
data class FuturesOi(
    val symbol: String,
    /** Near-month close. */
    val price: Double,
    val priceChangePercent: Double?,
    /** Contracts open across all expiries, in shares. */
    val openInterest: Long,
    val oiChange: Long,
    val valueRupees: Double,
    val index: Boolean,
    /** [openInterest] by expiry date (ISO), to compare a live figure over the same contracts. */
    val expiryOi: Map<String, Long> = emptyMap(),
) {
    /**
     * Open-interest change in per cent for the session [session], against the session before.
     *
     * [fileDate] is the day these figures describe. When that is [session] itself the file's own
     * comparison answers; when it is the session before, [live] (open interest now, by expiry, in
     * shares like the file) is compared over the expiries not past on [session]. Null when they cannot
     * be compared: an older file, a remaining expiry with no live figure, or none remaining.
     */
    fun oiChangePercentAt(fileDate: LocalDate, session: LocalDate, live: Map<String, Long>): Double? {
        if (fileDate == session) return oiChangePercent
        var previous = session.minusDays(1)
        while (!MarketClock.isTradingDay(previous)) previous = previous.minusDays(1)
        if (fileDate != previous || expiryOi.isEmpty()) return null
        var before = 0L
        var now = 0L
        val today = session.toString()
        for ((expiry, held) in expiryOi) {
            // The broker drops an expired contract; the previous file still lists it.
            if (expiry < today) continue
            before += held
            now += live[expiry] ?: return null
        }
        return if (before > 0 && now > 0) (now - before) * 100.0 / before else null
    }

    val oiChangePercent: Double?
        get() = (openInterest - oiChange).takeIf { it > 0 }?.let { oiChange.toDouble() / it * 100.0 }

    /** Null when either move is too small to read anything into. */
    val buildUp: OiBuildUp?
        get() {
            val p = priceChangePercent ?: return null
            val o = oiChangePercent ?: return null
            if (kotlin.math.abs(p) < Derivatives.PRICE_MOVE || kotlin.math.abs(o) < Derivatives.OI_MOVE) return null
            return when {
                p > 0 && o > 0 -> OiBuildUp.LONG_BUILD_UP
                p > 0 -> OiBuildUp.SHORT_COVERING
                o > 0 -> OiBuildUp.SHORT_BUILD_UP
                else -> OiBuildUp.LONG_UNWINDING
            }
        }
}

/** One participant class's open derivatives contracts, from `fao_participant_oi`. */
data class ParticipantOi(
    /** Client, DII, FII, Pro. */
    val participant: String,
    val indexFuturesLong: Long,
    val indexFuturesShort: Long,
    val stockFuturesLong: Long,
    val stockFuturesShort: Long,
    val indexCallsLong: Long,
    val indexPutsLong: Long,
    val indexCallsShort: Long,
    val indexPutsShort: Long,
) {
    /** Share of this participant's index-futures position that is long, 0–100. */
    val indexFuturesLongPercent: Double?
        get() = (indexFuturesLong + indexFuturesShort).takeIf { it > 0 }?.let { indexFuturesLong * 100.0 / it }

    val indexFuturesNet: Long get() = indexFuturesLong - indexFuturesShort

    /** Bought calls and sold puts against bought puts and sold calls: options leaning up. */
    val indexOptionsNet: Long get() = (indexCallsLong + indexPutsShort) - (indexPutsLong + indexCallsShort)
}

/** A bulk or block deal from the exchange's daily file, with who was on the other side. */
data class BulkDeal(
    val date: String,
    val symbol: String,
    val securityName: String,
    val client: String,
    val buy: Boolean,
    val quantity: Long,
    val price: Double,
    val block: Boolean,
) {
    val valueRupees: Double get() = quantity * price
}

data class DerivativesDay(
    /** The session the files describe, ISO date. */
    val date: String? = null,
    val futures: Map<String, FuturesOi> = emptyMap(),
    val participants: List<ParticipantOi> = emptyList(),
    val bulkDeals: List<BulkDeal> = emptyList(),
    val fetchedAtMillis: Long = 0L,
) {
    fun participant(name: String): ParticipantOi? =
        participants.firstOrNull { it.participant.equals(name, ignoreCase = true) }

    /**
     * Stocks under [kind], the biggest open-interest moves first, weighted by turnover so
     * a thin contract's large percentage does not crowd out the names people trade.
     */
    fun buildUps(kind: OiBuildUp, limit: Int = 10): List<FuturesOi> =
        futures.values.filter { !it.index && it.buildUp == kind }
            .sortedByDescending { kotlin.math.abs(it.oiChangePercent ?: 0.0) * kotlin.math.ln(1.0 + it.valueRupees / 1e7) }
            .take(limit)
}

object Derivatives {

    /** Price moves smaller than this, in per cent, say nothing about who traded. */
    const val PRICE_MOVE = 0.25

    /** Open-interest moves smaller than this, in per cent, are noise. */
    const val OI_MOVE = 1.0

    /** At this share of its open-interest limit a stock is one bad day from the ban. */
    const val NEAR_BAN_PERCENT = 80.0

    /**
     * The UDiFF F&O bhavcopy (`BhavCopy_NSE_FO_…csv`), futures rows only.
     *
     * Takes lines rather than one string: the file is about eight megabytes, nearly all of
     * it option rows this drops.
     */
    fun futures(lines: Sequence<String>): Pair<String?, Map<String, FuturesOi>> {
        val it = lines.iterator()
        if (!it.hasNext()) return null to emptyMap()
        val header = it.next().split(',').map { h -> h.trim() }
        fun at(name: String) = header.indexOf(name)
        val type = at("FinInstrmTp")
        val symbol = at("TckrSymb")
        val expiry = at("XpryDt")
        val close = at("ClsPric")
        val prev = at("PrvsClsgPric")
        val oi = at("OpnIntrst")
        val oiChange = at("ChngInOpnIntrst")
        val value = at("TtlTrfVal")
        val date = at("TradDt")
        if (listOf(type, symbol, expiry, close, prev, oi, oiChange).any { i -> i < 0 }) return null to emptyMap()

        class Acc(val index: Boolean) {
            var nearExpiry = "~"
            var price = 0.0
            var prevClose = 0.0
            var oi = 0L
            var change = 0L
            var value = 0.0
            val byExpiry = HashMap<String, Long>()
        }
        val acc = HashMap<String, Acc>()
        var sessionDate: String? = null
        while (it.hasNext()) {
            val line = it.next()
            // Cheap reject before splitting: option rows are nine in ten.
            if (!line.contains(",STF,") && !line.contains(",IDF,")) continue
            val f = line.split(',')
            if (f.size <= maxOf(oi, oiChange, close, prev)) continue
            val kind = f[type].trim()
            if (kind != "STF" && kind != "IDF") continue
            val name = f[symbol].trim().uppercase(Locale.US).takeIf { s -> s.isNotEmpty() } ?: continue
            if (sessionDate == null && date >= 0) sessionDate = f[date].trim().takeIf { d -> d.isNotEmpty() }
            val a = acc.getOrPut(name) { Acc(kind == "IDF") }
            val held = f[oi].trim().toDoubleOrNull()?.toLong() ?: 0L
            a.oi += held
            a.change += f[oiChange].trim().toDoubleOrNull()?.toLong() ?: 0L
            if (value >= 0) a.value += f[value].trim().toDoubleOrNull() ?: 0.0
            val exp = f[expiry].trim()
            a.byExpiry[exp] = (a.byExpiry[exp] ?: 0L) + held
            // ISO dates compare as text; the nearest expiry carries the price.
            if (exp < a.nearExpiry) {
                a.nearExpiry = exp
                a.price = f[close].trim().toDoubleOrNull() ?: 0.0
                a.prevClose = f[prev].trim().toDoubleOrNull() ?: 0.0
            }
        }
        val out = acc.mapNotNull { (name, a) ->
            if (a.price <= 0 || a.oi <= 0) return@mapNotNull null
            name to FuturesOi(
                symbol = name,
                price = a.price,
                priceChangePercent = a.prevClose.takeIf { p -> p > 0 }?.let { p -> (a.price - p) / p * 100.0 },
                openInterest = a.oi,
                oiChange = a.change,
                valueRupees = a.value,
                index = a.index,
                expiryOi = a.byExpiry,
            )
        }.toMap()
        return sessionDate to out
    }

    /** `fao_participant_oi_DDMMYYYY.csv`: a title line, a header, then one row a participant. */
    fun participants(csv: String): List<ParticipantOi> {
        val lines = csv.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val headerAt = lines.indexOfFirst { it.startsWith("Client Type", ignoreCase = true) }
        if (headerAt < 0) return emptyList()
        val header = lines[headerAt].split(',').map { it.trim().lowercase(Locale.US) }
        fun col(name: String) = header.indexOf(name.lowercase(Locale.US))
        val cols = listOf(
            "Future Index Long", "Future Index Short", "Future Stock Long", "Future Stock Short",
            "Option Index Call Long", "Option Index Put Long", "Option Index Call Short", "Option Index Put Short",
        ).map(::col)
        if (cols.any { it < 0 }) return emptyList()
        return lines.drop(headerAt + 1).mapNotNull { line ->
            val f = line.split(',').map { it.trim() }
            val who = f.firstOrNull()?.takeIf { it.isNotEmpty() && !it.equals("TOTAL", ignoreCase = true) } ?: return@mapNotNull null
            val n = cols.map { i -> f.getOrNull(i)?.toDoubleOrNull()?.toLong() ?: return@mapNotNull null }
            ParticipantOi(who, n[0], n[1], n[2], n[3], n[4], n[5], n[6], n[7])
        }
    }

    /**
     * `combineoi_DDMMYYYY.csv`: each F&O stock's open interest against its market-wide
     * position limit, as a percentage. Past 95 % the stock enters the ban.
     */
    fun limitUse(csv: String): Map<String, Double> {
        val lines = csv.lineSequence().iterator()
        if (!lines.hasNext()) return emptyMap()
        val header = lines.next().split(',').map { it.trim().lowercase(Locale.US) }
        val symbol = header.indexOf("nse symbol")
        val mwpl = header.indexOf("mwpl")
        val futEq = header.indexOf("future equivalent open interest")
        if (symbol < 0 || mwpl < 0 || futEq < 0) return emptyMap()
        val out = HashMap<String, Double>()
        while (lines.hasNext()) {
            val f = lines.next().split(',').map { it.trim() }
            val name = f.getOrNull(symbol)?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() } ?: continue
            val limit = f.getOrNull(mwpl)?.toDoubleOrNull()?.takeIf { it > 0 } ?: continue
            val held = f.getOrNull(futEq)?.toDoubleOrNull() ?: continue
            out[name] = held / limit * 100.0
        }
        return out
    }

    /**
     * `bulk.csv` or `block.csv`: Date, Symbol, Security Name, Client Name, Buy/Sell,
     * Quantity Traded, Trade Price, then (bulk only) Remarks. Names can hold commas, so
     * quoted fields are honoured.
     */
    fun deals(csv: String, block: Boolean): List<BulkDeal> = csv.lineSequence().drop(1).mapNotNull { line ->
        val f = splitCsv(line).map { it.trim() }
        if (f.size < 7) return@mapNotNull null
        val symbol = f[1].uppercase(Locale.US).takeIf { it.isNotEmpty() } ?: return@mapNotNull null
        val quantity = f[5].replace(",", "").toDoubleOrNull()?.toLong() ?: return@mapNotNull null
        val price = f[6].replace(",", "").toDoubleOrNull() ?: return@mapNotNull null
        BulkDeal(
            date = f[0],
            symbol = symbol,
            securityName = f[2],
            client = f[3],
            buy = f[4].startsWith("B", ignoreCase = true),
            quantity = quantity,
            price = price,
            block = block,
        )
    }.toList()

    /**
     * Reads the first CSV inside a zip, streaming, without holding the unpacked file.
     * Null when the bytes are not a zip or it holds no CSV: a missing archive file is an
     * HTML page, which has no entries.
     */
    fun <T> fromZip(bytes: ByteArray, read: (Sequence<String>) -> T): T? =
        java.util.zip.ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: return@use null
                if (!entry.isDirectory && entry.name.endsWith(".csv", ignoreCase = true)) break
            }
            read(zip.bufferedReader().lineSequence())
        }

    private fun splitCsv(line: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        var quoted = false
        for (c in line) {
            when {
                c == '"' -> quoted = !quoted
                c == ',' && !quoted -> {
                    out += current.toString()
                    current.clear()
                }
                else -> current.append(c)
            }
        }
        out += current.toString()
        return out
    }
}
