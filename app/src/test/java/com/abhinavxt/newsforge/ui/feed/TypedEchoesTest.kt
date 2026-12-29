package com.abhinavxt.newsforge.ui.feed

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TypedEchoesTest {

    private val echoes = TypedEchoes()

    @Test
    fun aLateEchoDoesNotReplaceWhatWasTypedSince() {
        listOf("a", "ab", "abc").forEach(echoes::sent)
        assertFalse(echoes.isForeign("a"))
        assertFalse(echoes.isForeign("abc"))
    }

    @Test
    fun clearingFromElsewhereIsTaken() {
        listOf("a", "ab").forEach(echoes::sent)
        assertFalse(echoes.isForeign("ab"))
        assertTrue(echoes.isForeign(""))
    }

    @Test
    fun anEchoSettlesTheOnesSkippedBeforeIt() {
        listOf("a", "", "b").forEach(echoes::sent)
        assertFalse(echoes.isForeign("b"))
        assertTrue(echoes.isForeign(""))
        assertTrue(echoes.isForeign("a"))
    }

    @Test
    fun nothingTypedMeansEveryChangeIsForeign() {
        assertTrue(echoes.isForeign("tcs"))
    }
}
