package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.scan.PriceLoad
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate

/** How a page's load of the daily files stands. */
data class LoadState(
    val wanted: Int = 0,
    /** The sessions scans can read, oldest first. */
    val held: List<LocalDate> = emptyList(),
    /** Set while loading stands still though not all is in. */
    val hold: Hold? = null,
)

/**
 * Loads [wanted] sessions while collected, a stage at a time so that each can be scanned as soon as it
 * is in. [wanted] is asked again before each file, so leaving Wi-Fi stops the year. A load that had to
 * stop goes on when its wait is over, or when [offline] says the phone is online again.
 */
fun SessionFileRepository.whileWatched(offline: Flow<Boolean>, wanted: () -> Int): Flow<LoadState> = channelFlow {
    var goal = wanted()
    var told = 0
    fun tell() {
        val held = run()
        told = held.size
        trySend(LoadState(goal, held, hold()?.takeIf { held.size < goal }))
    }
    adopt()
    launch { offline.drop(1).filter { !it }.collect { online() } }
    // Delivery and the sync bring files too.
    launch { version.collect { tell() } }
    while (true) {
        goal = wanted()
        val seen = released.value
        tell()
        for (stage in PriceLoad.STAGES.filter { it <= goal }) if (load(stage, wanted) { got, _ -> if (got > told) tell() } < stage) break
        tell()
        val stopped = hold() != null
        while (wanted() == goal && released.value == seen && (!stopped || hold() != null)) {
            withTimeoutOrNull(CHECK_MS) { released.first { it != seen } }
        }
    }
}.conflate().flowOn(Dispatchers.IO)

/** How often a load at rest looks whether the network has changed or its wait is over. */
private const val CHECK_MS = 5_000L
