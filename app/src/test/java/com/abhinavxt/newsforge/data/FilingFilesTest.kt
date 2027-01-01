package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.data.net.FeedFetcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class FilingFilesTest {
    @get:Rule val temp = TemporaryFolder()

    private val url = "https://example.com/a.pdf"
    private val nse = "https://nsearchives.nseindia.com/corporate/a.pdf"
    private val asked = CopyOnWriteArrayList<Request>()
    private val folder by lazy { File(temp.root, "filings-pdf") }

    /** The network, answered by [body] without leaving the machine. */
    private fun files(code: Int = 200, body: (Request) -> ResponseBody): FilingFiles {
        val fake = Interceptor { chain ->
            val request = chain.request()
            asked += request
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("said").body(body(request)).build()
        }
        val fetcher = FeedFetcher(OkHttpClient.Builder().addInterceptor(fake).build())
        return FilingFiles(MarketExtrasRepository(fetcher, warn = {}), folder)
    }

    private fun pdf(text: String = "%PDF-1.7 body") = text.toResponseBody("application/pdf".toMediaType())
    private fun page() = "  <!DOCTYPE html><html>Access denied</html>".toResponseBody("text/html".toMediaType())
    private fun left() = folder.listFiles().orEmpty().map { it.name }
    private fun downloads(of: String) = asked.count { it.url.toString() == of }
    private fun failed(got: FilingFiles.Got) = (got as FilingFiles.Got.Failed).message

    @Test
    fun aGoodFileIsKeptAndReadAgainWithoutTheNetwork() = runBlocking {
        val files = files { pdf() }
        val first = files.get(url) as FilingFiles.Got.Ready
        val again = files.get(url) as FilingFiles.Got.Ready
        assertEquals(first.file, again.file)
        assertEquals("%PDF-1.7 body", again.file.readText())
        assertEquals(1, asked.size)
        assertEquals(listOf(first.file.name), left())
    }

    @Test
    fun aPageInsteadOfTheFileLeavesNothing() = runBlocking {
        assertEquals("The site sent a page, not a PDF.", failed(files { page() }.get(url)))
        assertEquals(emptyList<String>(), left())
        assertEquals(1, asked.size)
    }

    @Test
    fun aFailureLeavesNothing() = runBlocking {
        assertEquals("The site answered 500.", failed(files(code = 500) { pdf() }.get(url)))
        assertEquals("Couldn't reach the site. Check the connection.", failed(files { throw IOException("no route") }.get(url)))
        assertEquals(emptyList<String>(), left())
    }

    @Test
    fun anExchangeBlockPageIsTakenAsARefusalAndTriedOnceMore() = runBlocking {
        assertEquals("The site sent a page, not a PDF.", failed(files { page() }.get(nse)))
        assertEquals(2, downloads(nse))
        assertEquals(emptyList<String>(), left())
    }

    @Test
    fun aFileRefusedForItsSizeIsDownloadedOnce() = runBlocking {
        val large = object : ResponseBody() {
            override fun contentType() = "application/pdf".toMediaType()
            override fun contentLength() = 51L * 1024 * 1024
            override fun source() = Buffer()
        }
        val files = files { if (it.url.toString() == nse) large else pdf() }
        assertEquals("This file is too large to show here.", failed(files.get(nse)))
        assertEquals(1, downloads(nse))
        // Primed before it, and not again after.
        assertEquals(nse, asked.last().url.toString())
        assertEquals(emptyList<String>(), left())
    }

    @Test
    fun bseIsSentTheExchangesHeaders() = runBlocking {
        files { pdf() }.get("https://www.bseindia.com/xml-data/a.pdf")
        val sent = asked.single()
        assertEquals(FeedFetcher.NSE_HOME, sent.header("Referer"))
        assertEquals("en-US,en;q=0.9", sent.header("Accept-Language"))
    }

    @Test
    fun aCancelledDownloadLeavesNothing() = runBlocking {
        val halfway = CountDownLatch(1)
        val release = CountDownLatch(1)
        val stalled = object : Source {
            private var sent = false
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (!sent) {
                    sent = true
                    sink.writeUtf8("%PDF-half")
                    return 9
                }
                halfway.countDown()
                release.await(10, TimeUnit.SECONDS)
                throw IOException("cancelled")
            }

            override fun timeout() = Timeout.NONE
            override fun close() = Unit
        }
        val files = files { stalled.buffer().asResponseBody("application/pdf".toMediaType()) }
        val job = launch(Dispatchers.IO) { files.get(url) }
        assertTrue(halfway.await(10, TimeUnit.SECONDS))
        job.cancelAndJoin()
        release.countDown()
        // The network's own thread tidies up after itself.
        repeat(200) { if (left().isNotEmpty()) delay(10) }
        assertEquals(emptyList<String>(), left())
    }
}
