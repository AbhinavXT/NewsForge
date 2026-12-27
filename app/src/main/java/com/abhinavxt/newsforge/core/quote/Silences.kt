package com.abhinavxt.newsforge.core.quote

import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Quote requests NSE did not answer: when each symbol's last one was asked, until one is answered. */
object Silences {
    private val TIME = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.US).withZone(MarketClock.ZONE)

    fun note(all: Map<String, Long>, symbol: String, answered: Boolean, now: Long): Map<String, Long> =
        if (answered) all - symbol else all + (symbol to now)

    /** [retried] once a later request has failed too; seconds, so that a second failure in a minute still shows. */
    fun line(atMillis: Long, retried: Boolean): String =
        "NSE did not answer${if (retried) " again" else ""} at ${TIME.format(Instant.ofEpochMilli(atMillis))}, " +
            "so its live figures, and any trade-to-trade note, are missing."
}
