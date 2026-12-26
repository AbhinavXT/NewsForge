package com.abhinavxt.newsforge.core.sync

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/** The steps of one tick, named so their order and limits can be tested without a phone. */
class TickSteps<R>(
    val before: suspend () -> Unit,
    val refresh: suspend () -> R,
    val stories: suspend () -> Unit,
    val preOpen: suspend () -> Unit,
    val quotes: suspend () -> Unit,
    val board: suspend () -> Unit,
    val setUps: suspend () -> Unit,
    val warmUp: suspend () -> Unit,
)

/** One warm-up at a time, since it runs outside the tick's lock. */
private val warming = Mutex()

data class TickLimits(val tickMillis: Long, val boardMillis: Long, val warmUpMillis: Long)

/**
 * The alert steps under this lock, news straight after the refresh. The Board scan and the warm-up
 * can hang on a history source, so each has its own limit; the warm-up also runs last and outside
 * the lock, since it posts nothing.
 *
 * @return the refresh's answer, kept even when a later step runs out of time.
 */
suspend fun <R> Mutex.tick(limits: TickLimits, steps: TickSteps<R>): R? {
    var report: R? = null
    turn(limits.tickMillis) {
        steps.before()
        report = steps.refresh()
        steps.stories()
        steps.preOpen()
        steps.quotes()
        withTimeoutOrNull(limits.boardMillis) { steps.board() }
        steps.setUps()
    }
    if (warming.tryLock()) {
        try {
            withTimeoutOrNull(limits.warmUpMillis) { steps.warmUp() }
        } finally {
            warming.unlock()
        }
    }
    return report
}
