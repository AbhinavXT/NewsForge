package com.abhinavxt.newsforge.core.notify

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

class AlertTypeTest {

    @Test
    fun theTypesThatIgnoreQuietHoursAreTheSameAsBefore() {
        assertEquals(
            listOf("PRICE", "INDICATOR", "PAPER", "MORNING_BRIEF", "EVENING_WRAP", "SCAN_DIGEST", "FLIPS", "STRENGTH"),
            AlertType.entries.filterNot { it.quiet }.map { it.name },
        )
    }

    @Test
    fun everyWayOfPostingIsListed() {
        val notifier = File("src/main/java/com/abhinavxt/newsforge/notify/Notifier.kt").readText()
        val posters = Regex("""(?m)^ {4}fun (post\w*)\(""").findAll(notifier).map { it.groupValues[1] }.toSet()
        assertEquals(posters, AlertType.entries.map { it.poster }.toSet())
    }
}
