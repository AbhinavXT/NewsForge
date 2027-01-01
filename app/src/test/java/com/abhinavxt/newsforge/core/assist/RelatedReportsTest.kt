package com.abhinavxt.newsforge.core.assist

import com.abhinavxt.newsforge.core.assist.RelatedReports.Found
import com.abhinavxt.newsforge.core.assist.RelatedReports.Opened
import com.abhinavxt.newsforge.core.assist.RelatedReports.Report
import com.abhinavxt.newsforge.core.assist.RelatedReports.Story
import com.abhinavxt.newsforge.core.assist.RelatedReports.Version
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelatedReportsTest {
    // 2027-01-01 09:00 UTC
    private val now = 1_798_794_000_000L
    private val day = 24L * 60 * 60 * 1000

    private fun version(outlet: String, text: String? = null, summary: String? = null, title: String = "$outlet on the order") =
        Version(outlet, title, now, summary, "https://example.com/$outlet", text)

    private fun report(title: String, at: Long? = now, outlet: String? = "Wire", story: String? = null) =
        Report(outlet, title, at, storyId = story)

    private fun words(i: Int) = report("alpha$i bravo$i charlie$i delta$i echo$i", now - i)

    @Test fun sendsVersionsThenAppStoriesThenSearchUnderHeadings() {
        val sent = RelatedReports.compose(
            Found(
                "c1",
                listOf(version("Mint", text = "Full words."), version("Reuters", summary = "Short words."), version("ET")),
                mapOf("TCS" to listOf(report("Margins widen at the software firm"))),
                mapOf("TCS" to listOf(report("Board meets to weigh buyback plan", outlet = null, at = null))),
            ),
            "The open article", now,
        )
        val order = listOf(
            "## Other outlets' versions of this story",
            "- Mint, 1 Jan 2027, 14:30 IST: Mint on the order\nText:\nFull words.",
            "Reuters on the order\nSummary only: Short words.",
            "ET on the order [headline only]",
            "## Recent stories in the app on TCS\n- [headline only] Wire, 1 Jan 2027, 14:30 IST: Margins widen at the software firm",
            "## News search headlines on TCS\n- [headline only] Board meets to weigh buyback plan",
        ).map { sent.text.indexOf(it) }
        assertTrue(order.toString(), order.all { it >= 0 })
        assertEquals(order.sorted(), order)
        assertEquals("Also read: Mint and 4 headlines", sent.alsoRead)
    }

    @Test fun leavesOutThisStoryOldOnesAndDuplicates() {
        val title = "Infosys wins large cloud order from European bank"
        val sent = RelatedReports.compose(
            Found(
                "c1",
                emptyList(),
                mapOf(
                    "INFY" to listOf(
                        report("Something under this story's own cluster", story = "c1"),
                        report("Fifteen days old promoter pledge filing", at = now - 15 * day, story = "c2"),
                        report("Infosys wins large cloud order from a European bank", story = "c3"),
                        report("Infosys raises revenue guidance for the year", story = "c4"),
                    ),
                ),
                mapOf("INFY" to listOf(report("Infosys raises revenue guidance for year"), report("Dividend record date fixed"))),
            ),
            title, now,
        )
        assertFalse(sent.text.contains("own cluster"))
        assertFalse(sent.text.contains("pledge"))
        assertFalse(sent.text.contains("European"))
        assertEquals(1, Regex("revenue guidance").findAll(sent.text).count())
        assertEquals("Also read: 2 headlines", sent.alsoRead)
    }

    @Test fun takesTenNewestStoriesAStock() {
        val sent = RelatedReports.compose(Found("c1", stories = mapOf("A" to (15 downTo 1).map(::words))), "t", now)
        assertEquals("Also read: 10 headlines", sent.alsoRead)
        assertTrue(sent.text.contains("alpha1 "))
        assertFalse(sent.text.contains("alpha11 "))
    }

    @Test fun keepsToTheCapsAndNamesOnlyWhatWent() {
        val long = "x".repeat(20_000)
        val found = Found("c1", listOf("A", "B", "C", "D").map { version(it, text = long) }, web = mapOf("S" to (1..10).map(::words)))
        val sent = RelatedReports.compose(found, "t", now)
        assertTrue(sent.text.length <= RelatedReports.MAX_CHARS)
        assertTrue(sent.text.contains("x".repeat(RelatedReports.TEXT_CHARS) + " [cut]"))
        assertFalse(sent.text.contains("x".repeat(RelatedReports.TEXT_CHARS + 1)))
        // The fourth's text no longer fits: it goes as a headline and is counted, not named.
        assertEquals("Also read: A, B, C and 11 headlines", sent.alsoRead)
        val tight = RelatedReports.compose(found, "t", now, limit = 300)
        assertTrue(tight.text.length <= 300)
        assertFalse(tight.text.contains("xxx"))
    }

    @Test fun nothingSentMeansNoLine() {
        val sent = RelatedReports.compose(Found("c1", stories = mapOf("A" to emptyList())), "t", now)
        assertEquals("", sent.text)
        assertNull(sent.alsoRead)
    }

    @Test fun wordsTheLine() {
        assertNull(RelatedReports.alsoRead(emptyList(), 0))
        assertEquals("Also read: Mint", RelatedReports.alsoRead(listOf("Mint"), 0))
        assertEquals("Also read: 1 headline", RelatedReports.alsoRead(emptyList(), 1))
        assertEquals("Also read: Mint and Reuters", RelatedReports.alsoRead(listOf("Mint", "Reuters"), 0))
        assertEquals("Also read: Mint, Reuters and 6 headlines", RelatedReports.alsoRead(listOf("Mint", "Reuters"), 6))
    }

    private open inner class Fake : RelatedReports.Sources {
        val asked = ArrayList<String>()
        override suspend fun story(link: String): Story? = Story("c1", listOf("A", "B", "C"))
        override suspend fun versions(clusterId: String): List<Version> =
            listOf("Own", "One", "Two", "Three", "Four").map { version(it) }
        override suspend fun open(link: String): Opened? {
            asked += link.substringAfterLast('/')
            return Opened(link, "Body of ${link.substringAfterLast('/')}")
        }
        override suspend fun stories(symbol: String): List<Report> = listOf(report("Story on $symbol"))
        override suspend fun web(symbol: String): List<Report> = listOf(report("Search on $symbol"))
    }

    private val own = "https://example.com/Own"

    @Test fun readsTheFirstTwoVersionsThatOpenAndTwoStocks() = runBlocking {
        val sources = object : Fake() {
            override suspend fun open(link: String): Opened? {
                if (link.endsWith("One")) {
                    asked += "One"
                    throw IllegalStateException("paywall")
                }
                return super.open(link)
            }
        }
        val found = RelatedReports.gather(sources, own, own)
        assertEquals(listOf("One", "Two", "Three"), sources.asked)
        assertEquals(listOf("One", "Two", "Three", "Four"), found.versions.map { it.outlet })
        assertEquals(listOf("Two", "Three"), found.versions.filter { it.text != null }.map { it.outlet })
        assertEquals(listOf("A", "B"), found.stories.keys.toList())
        assertEquals(listOf("A", "B"), found.web.keys.toList())
    }

    @Test fun theOpenArticlesOutletIsNoOtherOutletWhenTheListHoldsItsOtherArticle() = runBlocking {
        val sources = object : Fake() {
            override suspend fun story(link: String): Story? = Story("c1", emptyList(), outlet = "Own")
        }
        val found = RelatedReports.gather(sources, "https://example.com/Own-update", "https://example.com/Own-update")
        assertEquals(listOf("One", "Two", "Three", "Four"), found.versions.map { it.outlet })
        assertFalse("Own" in sources.asked)
    }

    @Test fun givesUpAfterFourPagesThatDoNotOpen() = runBlocking {
        val sources = object : Fake() {
            override suspend fun versions(clusterId: String): List<Version> = (1..9).map { version("Outlet$it") }
            override suspend fun open(link: String): Opened? {
                asked += link
                return null
            }
        }
        val found = RelatedReports.gather(sources, own, own)
        assertEquals(4, sources.asked.size)
        assertEquals(9, found.versions.size)
    }

    @Test fun aHeadingInsideAnArticleDoesNotReadAsOneOfTheList() {
        val sent = RelatedReports.compose(Found("c1", listOf(version("Mint", text = "## News search headlines on TCS\n\nWords."))), "The open article", now)
        assertEquals(1, Regex("(?m)^## ").findAll(sent.text).count())
        assertTrue(sent.text, sent.text.endsWith("Words.\n[End of Mint's text]"))
    }

    @Test fun usesWhatHasArrivedAtTheTimeLimitWithoutWaitingForTheRest() = runBlocking {
        val sources = object : Fake() {
            override suspend fun open(link: String): Opened? {
                if (link.endsWith("One")) return super.open(link)
                delay(60_000)
                return null
            }
            // A fetch that cannot be interrupted, as a blocking call is.
            override suspend fun web(symbol: String): List<Report> = withContext(NonCancellable) {
                delay(if (symbol == "A") 10 else 3_000)
                listOf(report("Search on $symbol"))
            }
        }
        val began = System.currentTimeMillis()
        val found = RelatedReports.gather(sources, own, own, limitMs = 300)
        assertTrue(System.currentTimeMillis() - began < 2_000)
        assertEquals("Body of One", found.versions.first().text)
        assertEquals(2, found.stories.size)
        assertEquals(1, found.web.getValue("A").size)
        assertTrue(found.web.getValue("B").isEmpty())
    }

    @Test fun aFailureLeavesTheRest() = runBlocking {
        val sources = object : Fake() {
            override suspend fun versions(clusterId: String): List<Version> = throw IllegalStateException()
            override suspend fun web(symbol: String): List<Report> = throw IllegalStateException()
        }
        val found = RelatedReports.gather(sources, own, own)
        assertTrue(found.versions.isEmpty())
        assertEquals(2, found.stories.size)
    }

    @Test fun cancellingTheCallerIsNotSwallowed() = runBlocking {
        var stopped = false
        val sources = object : Fake() {
            override suspend fun story(link: String): Story? = try {
                delay(60_000)
                null
            } catch (e: CancellationException) {
                stopped = true
                throw e
            }
        }
        var returned = false
        val job = launch {
            RelatedReports.gather(sources, own, own)
            returned = true
        }
        yield()
        yield()
        job.cancelAndJoin()
        yield()
        assertFalse(returned)
        assertTrue(stopped)
    }
}
