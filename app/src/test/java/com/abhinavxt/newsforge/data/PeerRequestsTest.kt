package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import com.abhinavxt.newsforge.ui.links.PeerFiguresViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.GZIPOutputStream

/** Every request is answered here from a saved page; none leaves the machine. */
class PeerRequestsTest {
    @get:Rule val folder = TemporaryFolder()

    private val scope = CoroutineScope(Job() + Dispatchers.Default)
    private val asked = CopyOnWriteArrayList<String>()
    private val down = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var now = 1_000_000_000_000L

    @After fun stop() = scope.cancel()

    private fun page() = javaClass.getResource("/research/screener-tcs.html")!!.readBytes()

    private fun model(): PeerFiguresViewModel {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val symbol = chain.request().url.pathSegments[1]
            asked += symbol
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("x")
                // A page that is not a company's fails quietly; an HTTP error would log, which the JVM cannot.
                .body((if (symbol in down) "<html>sign in</html>".toByteArray() else page()).toResponseBody("text/html".toMediaType())).build()
        }.build()
        // Only search reads it, and it needs a Context that the JVM has none of.
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val directory = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, SymbolDirectory::class.java) as SymbolDirectory
        val saved = File(folder.root, "screener/TCS.html.gz").apply { parentFile!!.mkdirs() }
        GZIPOutputStream(saved.outputStream()).use { it.write(page()) }
        saved.setLastModified(now)
        // A clock that leaps, so the gap between requests costs the test nothing.
        return PeerFiguresViewModel(ResearchRepository(FeedFetcher(client), directory, folder.root) { 10_000L.let { now += it; now } }, "TCS", scope)
    }

    private fun PeerFiguresViewModel.settled() = runBlocking {
        withTimeout(30_000) { state.first { !it.loading && it.reading.isEmpty() } }
    }

    @Test fun `opening from a saved page asks nothing, and a tap asks one page a ticked peer`() {
        val model = model()
        assertEquals(6, model.settled().company!!.peers!!.peers.size)
        listOf("INFY", "HCLTECH", "WIPRO", "TECHM").forEach(model::tick)
        assertEquals(emptyList<String>(), asked.toList())

        model.lookCloser()
        assertEquals(setOf("INFY", "HCLTECH", "WIPRO"), model.settled().pages.keys)
        assertEquals(listOf("INFY", "HCLTECH", "WIPRO"), asked.toList())

        model.lookCloser()
        model.settled()
        assertEquals(3, asked.size)
    }

    @Test fun `a peer that fails keeps the others and can be tried again`() {
        val model = model()
        model.settled()
        down += "HCLTECH"
        listOf("INFY", "HCLTECH", "WIPRO").forEach(model::tick)
        model.lookCloser()
        val first = model.settled()
        assertEquals(setOf("INFY", "WIPRO"), first.pages.keys)
        assertEquals(setOf("HCLTECH"), first.failed)

        down.clear()
        asked.clear()
        model.retry("HCLTECH")
        val after = model.settled()
        assertEquals(3, after.pages.size)
        assertEquals(emptySet<String>(), after.failed)
        assertEquals(listOf("HCLTECH"), asked.toList())
    }
}
