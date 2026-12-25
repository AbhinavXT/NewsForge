package com.abhinavxt.newsforge.core.quote

import java.time.LocalDate
import java.util.Locale

/** The at-the-money implied volatility at one day's last reading, per cent. */
data class IvDay(val date: LocalDate, val iv: Double)

/** Whether options are cheap or dear against their own past, from one reading a day. */
object IvHistory {
    /** Fewer days than this say nothing about what is usual. */
    const val MIN_DAYS = 20
    private const val KEEP = 250

    /** In an option's last week its IV swings on expiry alone, so readings skip that week. */
    private const val MIN_DAYS_LEFT = 7

    /** The nearest expiry far enough out to compare one day with another. */
    fun expiryFor(expiries: List<String>, today: LocalDate): String? =
        expiries.mapNotNull { e -> OptionChains.parseExpiry(e)?.let { e to it } }.sortedBy { it.second }
            .firstOrNull { it.second - today.toEpochDay() >= MIN_DAYS_LEFT }?.first

    fun atm(ladder: OptionLadder): Double? {
        val row = ladder.rows.firstOrNull { it.strike == ladder.atmStrike } ?: return null
        return listOfNotNull(row.call.iv, row.put.iv).takeIf { it.isNotEmpty() }?.average()
    }

    fun merge(days: List<IvDay>, day: IvDay): List<IvDay> = (days.filter { it.date != day.date } + day).sortedBy { it.date }.takeLast(KEEP)

    /** The share of earlier days with a lower IV than the newest, per cent; null while there are too few. */
    fun percentile(days: List<IvDay>): Int? {
        val past = days.dropLast(1)
        if (past.size < MIN_DAYS) return null
        return past.count { it.iv < days.last().iv } * 100 / past.size
    }

    fun encode(days: List<IvDay>): String = days.joinToString(",") { "${it.date}:${"%.2f".format(Locale.US, it.iv)}" }

    fun decode(raw: String?): List<IvDay> = raw.orEmpty().split(',').mapNotNull { part ->
        val date = runCatching { LocalDate.parse(part.substringBefore(':')) }.getOrNull() ?: return@mapNotNull null
        part.substringAfter(':').toDoubleOrNull()?.let { IvDay(date, it) }
    }
}
