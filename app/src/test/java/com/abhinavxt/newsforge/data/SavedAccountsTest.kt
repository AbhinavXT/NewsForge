package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.zip.GZIPOutputStream

/** The accounts and documents screens read the saved page and nothing else. */
class SavedAccountsTest {

    @get:Rule val folder = TemporaryFolder()

    private var requests = 0

    // Every request is counted and fails.
    private val fetcher = FeedFetcher(OkHttpClient.Builder().addInterceptor { requests++; throw IOException() }.build())

    private fun repository(): ResearchRepository {
        // Only search reads it, and it needs a Context that the JVM has none of.
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val directory = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, SymbolDirectory::class.java) as SymbolDirectory
        return ResearchRepository(fetcher, directory, folder.root) { NOW }
    }

    private fun save(symbol: String, bytes: ByteArray) {
        val file = File(folder.root, "screener/$symbol.html.gz")
        file.parentFile!!.mkdirs()
        GZIPOutputStream(file.outputStream()).use { it.write(bytes) }
        file.setLastModified(1_000_000_000_000L)
    }

    @Test
    fun noReadablePageMeansNoRequest() {
        val research = repository()
        assertNull(research.savedAccounts("TCS"))
        save("LOGIN", "<html><h1>Login</h1></html>".toByteArray())
        assertNull(research.savedAccounts("LOGIN"))
        File(folder.root, "screener/BAD.html.gz").writeText("not gzip")
        assertNull(research.savedAccounts("BAD"))
        assertEquals(0, requests)
        // The count does see a request.
        runBlocking { fetcher.fetch(url = "https://example.invalid/", validators = null) }
        assertEquals(1, requests)
    }

    @Test
    fun anOldPageOpensWithoutARequest() {
        save("TCS", javaClass.getResource("/research/screener-tcs.html")!!.readBytes())
        val saved = repository().savedAccounts("tcs")
        assertNotNull(saved)
        assertEquals(5, saved!!.tables.size)
        assertEquals(1_000_000_000_000L, saved.readAtMillis)
        assertEquals(0, requests)
    }

    @Test
    fun documentsNeedNoRequestEither() {
        val research = repository()
        assertNull(research.savedDocuments("TCS"))
        save("TCS", javaClass.getResource("/research/screener-tcs.html")!!.readBytes())
        val saved = research.savedDocuments("tcs")!!
        assertEquals(15, saved.documents.annualReports!!.size)
        assertEquals(1_000_000_000_000L, saved.readAtMillis)
        assertEquals(0, requests)
    }

    private companion object {
        const val NOW = 1_800_000_000_000L
    }
}
