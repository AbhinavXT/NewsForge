package com.abhinavxt.newsforge.data

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class BatchReadTest {

    @Test
    fun `stocks read before the time limit are kept`() = runBlocking {
        val read = BacktestRepository.readWithin(listOf("A", "SLOW", "B"), 2_000, 3) { key ->
            if (key == "SLOW") delay(60_000)
            key.lowercase()
        }
        assertEquals(listOf("A" to "a", "B" to "b"), read.toList())
    }

    @Test
    fun `a read that swallows the limit is not counted`() = runBlocking {
        val read = BacktestRepository.readWithin(listOf("A"), 200, 1) { runCatching { delay(60_000) }.toString() }
        assertEquals(emptyMap<String, String>(), read)
    }
}
