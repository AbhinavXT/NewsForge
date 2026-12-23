package com.abhinavxt.newsforge.core.desk

import java.util.Locale

/**
 * Something the desk noticed about one company: an alert that fired, a strategy flip, a
 * promoter trade, a delivery spike, a pre-open gap.
 *
 * The desk already pushes each of these as prose, and the prose still rings as it always
 * did. This is the same event as data, sent alongside at minimum priority, so the app can
 * pin it to the company it concerns: on that company's page, on Today, next to the news
 * that may explain it. Prose can only be read; this can be filed.
 *
 * ## Wire format
 *
 * One event:
 *
 * ```json
 * {"nf":1,"kind":"alert","ts":1789600000,"symbol":"BEL","src":"alert",
 *  "text":"crossed above PDH 412","price":412.4,"chg":1.2}
 * ```
 *
 * Or several from one source, keyed by symbol (the flattener skips arrays):
 *
 * ```json
 * {"nf":1,"kind":"alert","ts":1789600000,"src":"insider",
 *  "a":{"BEL":{"text":"promoter buy ₹2 Cr","side":"buy"},"ITC":{"text":"pledge"}}}
 * ```
 */
data class DeskSignal(
    val symbol: String,
    val source: Source,
    val text: String,
    val price: Double? = null,
    val changePercent: Double? = null,
    /** buy, sell or exit, where the source has an opinion; null where it has none. */
    val side: String? = null,
    val atMillis: Long,
    /** The carrying message, so the same event read twice is recognisably one. */
    val messageId: String = "",
) {
    enum class Source(val wire: String, val label: String) {
        ALERT("alert", "Alert"),
        SIGNAL("signal", "Strategy"),
        INSIDER("insider", "Insider"),
        DELIVERY("delivery", "Delivery"),
        PREOPEN("preopen", "Pre-open"),
        BOARD("board", "Board"),
        RESULT("result", "Results");

        companion object {
            fun of(wire: String?): Source =
                entries.firstOrNull { it.wire == wire?.trim()?.lowercase(Locale.US) } ?: ALERT
        }
    }

    /** Bullish, bearish or neither, for colouring. */
    val tone: Int
        get() = when (side?.lowercase(Locale.US)) {
            "buy" -> 1
            "sell", "exit" -> -1
            else -> 0
        }
}

object DeskSignals {

    const val KIND: String = "alert"

    private const val BATCH_PREFIX = "a."

    /**
     * @param fallbackMillis when the message itself was received; used when the payload
     *   carries no `ts`, which the desk always sends but a hand-written test might not.
     */
    fun fromFlat(
        record: Map<String, String?>,
        messageId: String = "",
        fallbackMillis: Long = 0L,
    ): List<DeskSignal> {
        val version = record[DeskPayloads.VERSION_KEY]?.trim()?.toIntOrNull() ?: return emptyList()
        if (version != DeskPayloads.SUPPORTED_VERSION) return emptyList()
        if (record["kind"]?.trim()?.lowercase(Locale.US) != KIND) return emptyList()

        val at = record["ts"]?.trim()?.toLongOrNull()?.times(1000) ?: fallbackMillis
        val source = DeskSignal.Source.of(record["src"])

        val single = record["symbol"]?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotEmpty() }
        if (single != null) {
            val text = record["text"]?.trim().orEmpty()
            if (text.isEmpty()) return emptyList()
            return listOf(
                DeskSignal(
                    symbol = single,
                    source = source,
                    text = text,
                    price = number(record["price"]),
                    changePercent = number(record["chg"]),
                    side = record["side"]?.trim()?.takeIf { it.isNotEmpty() },
                    atMillis = at,
                    messageId = messageId,
                )
            )
        }

        val symbols = LinkedHashSet<String>()
        for (key in record.keys) {
            if (!key.startsWith(BATCH_PREFIX)) continue
            key.removePrefix(BATCH_PREFIX).substringBefore('.').takeIf { it.isNotEmpty() }
                ?.let { symbols += it }
        }
        return symbols.mapNotNull { raw ->
            val prefix = "$BATCH_PREFIX$raw."
            val text = record[prefix + "text"]?.trim().orEmpty()
            if (text.isEmpty()) return@mapNotNull null
            DeskSignal(
                symbol = raw.trim().uppercase(Locale.US),
                source = source,
                text = text,
                price = number(record[prefix + "price"]),
                side = record[prefix + "side"]?.trim()?.takeIf { it.isNotEmpty() },
                atMillis = at,
                messageId = messageId,
            )
        }
    }

    private fun number(raw: String?): Double? = raw?.trim()?.toDoubleOrNull()
}
