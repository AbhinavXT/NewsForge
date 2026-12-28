package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.research.HolderIndex
import com.abhinavxt.newsforge.core.research.QuarterHolders
import com.abhinavxt.newsforge.core.research.Shareholders
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.net.NseFilingsClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDate

/** Every request is answered here from the saved filings; none leaves the machine. */
class ShareholderRepositoryTest {
    @get:Rule val folder = TemporaryFolder()

    private fun file(name: String) = javaClass.getResourceAsStream("/nse/$name")!!.readBytes()

    private var requests = 0

    private fun repository(code: () -> Int = { 200 }, waitMillis: Long = 0): ShareholderRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            val url = chain.request().url.toString()
            val body = when {
                "share-holdings-master" in url -> file("shareholding-list.json").also { Thread.sleep(waitMillis) }
                url.endsWith(".xml") -> file("shareholding-titan.xml")
                else -> ByteArray(0)
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code()).message("x")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        var now = 0L
        val dir = folder.newFolder()
        val held = QuarterHolders("TITAN", LocalDate.of(2026, 9, 30), emptyList())
        dir.resolve("holders.jsonl").writeText(Shareholders.encode(held))
        // A clock that leaps, so the gap between requests costs the test nothing.
        return ShareholderRepository(NseFilingsClient(FeedFetcher(client)) { 10_000L.let { now += it; now } }, dir)
    }

    private fun ShareholderRepository.readPrevious() = runBlocking {
        load()
        startPrevious()
        scan.first { !it.running }
    }

    @Test
    fun readsTheQuarterBeforeAndThenHasNothingLeft() = runBlocking {
        val repository = repository()
        repository.readPrevious()
        assertEquals(2, repository.book.value.getValue("TITAN").size)
        assertEquals(emptyList<String>(), repository.lackingPrevious(repository.book.value))
    }

    @Test
    fun aCompanyNseDidNotAnswerForIsStillOffered() = runBlocking {
        val repository = repository(code = { 500 })
        repository.readPrevious()
        assertEquals(listOf("TITAN"), repository.lackingPrevious(repository.book.value))
    }

    @Test
    fun aStoppedReadDoesNotHideTheCompany() = runBlocking {
        val repository = repository(waitMillis = 500)
        repository.load()
        val reading = launch(Dispatchers.IO) { repository.ensure("TITAN") }
        delay(200)
        reading.cancelAndJoin()
        assertEquals(listOf("TITAN"), repository.lackingPrevious(repository.book.value))
    }

    @Test
    fun searchingAndFollowingAskNothingOfNse() = runBlocking {
        val repository = repository()
        repository.load()
        HolderIndex.of(repository.book.value).search("titan")
        val followed = FollowedInvestors(FakePreferences()).apply { follow("Ramesh Damani") }
        followed.investors.forEach { Shareholders.positions(it, repository.book.value) }
        assertEquals(0, requests)
    }
}
