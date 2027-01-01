package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.net.FetchResult
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Base64

class PdfRequestTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun theFileIsEncodedBetweenTheTwoHalvesAsItIsSent() {
        for (size in listOf(0, 1, 2, 3, 100_000)) {
            val bytes = ByteArray(size) { it.toByte() }
            val file = folder.newFile("f$size.pdf").apply { writeBytes(bytes) }
            val body = FileInJson("{\"data\":\"", file, "\",\"₹\":1}", "application/json".toMediaType())
            val sent = Buffer().also(body::writeTo)
            assertEquals(body.contentLength(), sent.size)
            assertEquals("{\"data\":\"" + Base64.getEncoder().encodeToString(bytes) + "\",\"₹\":1}", sent.readUtf8())
        }
    }

    @Test
    fun theStringForClaudeIsTheSameEncoding() {
        for (size in listOf(0, 1, 2, 3, 100_000)) {
            val bytes = ByteArray(size) { it.toByte() }
            val file = folder.newFile("s$size.pdf").apply { writeBytes(bytes) }
            assertEquals(Base64.getEncoder().encodeToString(bytes), base64Of(file))
        }
    }

    @Test
    fun claudeGetsADocumentBlockThenTheQuestion() {
        val blocks = claudeDocumentQuestion("QUJD", "What is this?")
        assertEquals(2, blocks.size)
        val source = blocks[0].asDocument().source().base64().get()
        assertEquals("QUJD", source.data())
        assertTrue(blocks[0].asDocument().cacheControl().isPresent)
        assertEquals("What is this?", blocks[1].asText().text())
    }

    private fun answering(body: ByteArray) = FeedFetcher(
        OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/pdf".toMediaType())).build()
        }.build(),
    )

    @Test
    fun aDownloadIsWrittenToItsFileAndRefusedPastTheLimit() = runBlocking {
        val into = folder.newFile("a.part")
        val bytes = ByteArray(200_000) { 7 }
        val ok = answering(bytes).fetch("https://example.com/a.pdf", validators = null, into = into, limit = 200_000)
        assertTrue(ok is FetchResult.Success)
        assertEquals(200_000L, into.length())
        val big = answering(bytes).fetch("https://example.com/a.pdf", validators = null, into = into, limit = 199_999)
        assertEquals(FeedFetcher.TOO_LARGE, (big as FetchResult.Failure).message)
    }
}
