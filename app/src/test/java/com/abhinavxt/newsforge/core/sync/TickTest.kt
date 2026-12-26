package com.abhinavxt.newsforge.core.sync

import kotlinx.coroutines.launch
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import org.junit.Assert.assertEquals
import org.junit.Test

class TickTest {

    private val ran = ArrayList<String>()

    private fun steps(
        quotes: suspend () -> Unit = { ran += "quotes" },
        board: suspend () -> Unit = { ran += "board" },
        warmUp: suspend () -> Unit = { ran += "warm" },
    ) = TickSteps(
        before = {},
        refresh = { ran += "refresh"; "report" },
        stories = { ran += "stories" },
        preOpen = { ran += "preopen" },
        quotes = quotes,
        board = board,
        setUps = { ran += "setups" },
        warmUp = warmUp,
    )

    @Test
    fun aHungBoardScanAndWarmUpStillLetTheAlertStepsRun() = runBlocking {
        val hung: suspend () -> Unit = { awaitCancellation() }
        val report = Mutex().tick(TickLimits(5_000, 20, 20), steps(board = hung, warmUp = hung))
        assertEquals("report", report)
        assertEquals(listOf("refresh", "stories", "preopen", "quotes", "setups"), ran)
    }

    @Test
    fun aSecondWarmUpIsSkippedWhileOneRuns() = runBlocking {
        val limits = TickLimits(5_000, 5_000, 5_000)
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val first = launch { Mutex().tick(limits, steps(warmUp = { started.complete(Unit); release.await() })) }
        started.await()
        ran.clear()
        Mutex().tick(limits, steps())
        assertEquals(listOf("refresh", "stories", "preopen", "quotes", "board", "setups"), ran)
        release.complete(Unit)
        first.join()
    }

    @Test
    fun theReportSurvivesTheWholeTickRunningOutOfTime() = runBlocking {
        val report = Mutex().tick(TickLimits(20, 5_000, 5_000), steps(quotes = { awaitCancellation() }))
        assertEquals("report", report)
        assertEquals(listOf("refresh", "stories", "preopen", "warm"), ran)
    }
}
