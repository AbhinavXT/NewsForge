package com.abhinavxt.newsforge.core.market

import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Which shelf of the overnight card an instrument sits on. */
enum class CueGroup(val label: String) {
    US("US futures"),
    ASIA("Asia"),
    MACRO("Commodities and currency"),
}

/** One instrument a pre-open reader checks before NSE opens. */
data class GlobalCue(
    val code: String,
    val label: String,
    val group: CueGroup,
    val last: Double,
    val change: Double?,
    val changePercent: Double?,
    /** When the price was struck, if the source said. */
    val atMillis: Long?,
    /** Rates are quoted in per cent; their change is in points, not a percentage. */
    val isYield: Boolean = false,
)

/**
 * The world's overnight markets, as an Indian trader reads them at 8:30.
 *
 * US index futures carry the overnight session the NSE open has to price in; Tokyo, Hong
 * Kong and Seoul trade alongside the Indian morning; crude and the rupee move costs for
 * half the index. Gift Nifty is already on the Today screen, from NSE itself.
 */
object GlobalCues {

    /** CNBC's codes, in the order the card shows them. */
    val INSTRUMENTS: List<Triple<String, String, CueGroup>> = listOf(
        Triple("@SP.1", "S&P 500 fut", CueGroup.US),
        Triple("@ND.1", "Nasdaq 100 fut", CueGroup.US),
        Triple("@DJ.1", "Dow fut", CueGroup.US),
        Triple(".N225", "Nikkei 225", CueGroup.ASIA),
        Triple(".HSI", "Hang Seng", CueGroup.ASIA),
        Triple(".KS11", "KOSPI", CueGroup.ASIA),
        Triple(".SSEC", "Shanghai", CueGroup.ASIA),
        Triple(".STI", "Straits Times", CueGroup.ASIA),
        Triple("@LCO.1", "Brent crude", CueGroup.MACRO),
        Triple("@GC.1", "Gold", CueGroup.MACRO),
        Triple(".DXY", "Dollar index", CueGroup.MACRO),
        Triple("INR=", "USD/INR", CueGroup.MACRO),
        Triple("US10Y", "US 10Y yield", CueGroup.MACRO),
    )

    val CODES: String get() = INSTRUMENTS.joinToString("|") { it.first }

    /**
     * @param rows one per quote, with CNBC's keys: `symbol`, `last`, `change`, `change_pct`,
     *   `last_time`. Numbers arrive formatted ("7,385.75", "+0.03%", "5.02%").
     */
    fun parse(rows: List<Map<String, String?>>): List<GlobalCue> {
        val bySymbol = rows.associateBy { it["symbol"]?.trim() }
        return INSTRUMENTS.mapNotNull { (code, label, group) ->
            val row = bySymbol[code] ?: return@mapNotNull null
            val last = num(row["last"]) ?: return@mapNotNull null
            GlobalCue(
                code = code,
                label = label,
                group = group,
                last = last,
                change = num(row["change"]),
                changePercent = num(row["change_pct"]),
                atMillis = time(row["last_time"]),
                isYield = row["last"]?.trim()?.endsWith("%") == true,
            )
        }
    }

    /**
     * A one-line read of the morning: the direction of US futures and Asia, and whether
     * crude or the dollar is pushing against Indian equities. Null with too little to say.
     */
    fun read(cues: List<GlobalCue>): String? {
        fun avg(group: CueGroup) = cues.filter { it.group == group }.mapNotNull { it.changePercent }
            .takeIf { it.isNotEmpty() }?.average()
        val us = avg(CueGroup.US)
        val asia = avg(CueGroup.ASIA)
        if (us == null && asia == null) return null
        val parts = ArrayList<String>()
        us?.let { parts += "US futures ${tilt(it)} (%+.2f%%)".format(Locale.US, it) }
        asia?.let { parts += "Asia ${tilt(it)} (%+.2f%%)".format(Locale.US, it) }
        cues.firstOrNull { it.code == "@LCO.1" }?.changePercent?.let {
            if (kotlin.math.abs(it) >= 1.5) parts += "crude ${if (it > 0) "up" else "down"} %.1f%%".format(Locale.US, kotlin.math.abs(it))
        }
        cues.firstOrNull { it.code == ".DXY" }?.changePercent?.let {
            if (kotlin.math.abs(it) >= 0.4) parts += "dollar ${if (it > 0) "firmer" else "softer"}"
        }
        return parts.joinToString(", ").replaceFirstChar(Char::uppercase)
    }

    private fun tilt(p: Double) = when {
        p >= 0.6 -> "strongly up"
        p >= 0.15 -> "up"
        p <= -0.6 -> "sharply down"
        p <= -0.15 -> "down"
        else -> "flat"
    }

    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSZ", Locale.US)

    private fun time(raw: String?): Long? = raw?.trim()?.takeIf(String::isNotEmpty)?.let {
        runCatching { OffsetDateTime.parse(it, TIME).toInstant().toEpochMilli() }.getOrNull()
    }

    private fun num(raw: String?): Double? =
        raw?.trim()?.replace(",", "")?.removeSuffix("%")?.removePrefix("+")?.toDoubleOrNull()?.takeIf { it.isFinite() }
}
