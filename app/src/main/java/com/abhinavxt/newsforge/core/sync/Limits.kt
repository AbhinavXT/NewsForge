package com.abhinavxt.newsforge.core.sync

import kotlinx.coroutines.withTimeoutOrNull

/**
 * How long each part of a tick may take. The parts that can hang on a price source run one after
 * another inside [TICK_MS], so together they must stay under it.
 */
object TickBudget {
    const val TICK_MS = 5L * 60 * 1000
    const val LIVE_QUOTES_MS = 60_000L
    const val BOARD_MS = 90_000L
    const val FOLLOWED_BARS_MS = 30_000L

    /** After the tick, outside its lock. */
    const val WARM_UP_MS = 60_000L
}

/** What a tick does with prices, in order. */
class QuoteSteps(
    val exchange: suspend () -> Unit,
    val live: suspend () -> Unit,
    val priceAlerts: suspend () -> Unit,
    val indicatorAlerts: suspend () -> Unit,
    val paper: suspend () -> Unit,
)

/** Live quotes are a stock at a time, so they are cut off and the alerts judged on the prices held. */
suspend fun quotePass(steps: QuoteSteps, liveMillis: Long = TickBudget.LIVE_QUOTES_MS) {
    steps.exchange()
    withTimeoutOrNull(liveMillis) { steps.live() }
    steps.priceAlerts()
    steps.indicatorAlerts()
    steps.paper()
}
