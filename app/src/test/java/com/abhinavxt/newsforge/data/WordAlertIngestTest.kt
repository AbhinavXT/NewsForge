package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.data.db.ArticleDao
import com.abhinavxt.newsforge.data.db.CalendarDao
import com.abhinavxt.newsforge.data.db.FeedDao
import com.abhinavxt.newsforge.data.db.FeedEntity
import com.abhinavxt.newsforge.data.db.FeedStateDao
import com.abhinavxt.newsforge.data.db.MuteDao
import com.abhinavxt.newsforge.data.db.NotifiedDao
import com.abhinavxt.newsforge.data.db.ScreenResultDao
import com.abhinavxt.newsforge.data.db.SymbolAlertDao
import com.abhinavxt.newsforge.data.db.WatchlistDao
import com.abhinavxt.newsforge.data.net.FeedFetcher
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.lang.reflect.Proxy

/** The words against the real [NewsRepository]: what they are shown, and that the feed is as it was. */
class WordAlertIngestTest {

    @get:Rule val folder = TemporaryFolder()

    /** The phrase stands past the 300 characters that are stored, in a filing the feed drops. */
    private val body = """[
        {"symbol":"TCS","desc":"Newspaper Publication","an_dt":"28-Dec-2026 12:05:00","attchmntFile":"https://example.invalid/n.pdf",
         "attchmntText":"${"Published as required. ".repeat(20)}It names a special window for shares."},
        {"symbol":"TCS","desc":"Bagging/Receiving of orders/contracts","an_dt":"28-Dec-2026 12:06:00","attchmntFile":"https://example.invalid/o.pdf",
         "attchmntText":"Receipt of work order. ${"More detail follows here. ".repeat(20)}"}
    ]"""

    private val inserted = ArrayList<String>()

    private inline fun <reified T> dao(crossinline answer: (String, Array<Any?>) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, args ->
            // A read that finds nothing is null; anything else that answers nothing is Unit.
            answer(method.name, args ?: emptyArray()) ?: if (method.name == "get") null else Unit
        } as T

    private fun feedPreferences(): FeedPreferences {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val made = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, FeedPreferences::class.java) as FeedPreferences
        FeedPreferences::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(made, FakePreferences())
        return made
    }

    private fun repository(watch: suspend (FeedKind, List<Map<String, String?>>) -> Unit): NewsRepository {
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            // No request leaves the machine.
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        val feed = FeedEntity("nse", "NSE", "https://example.invalid/api", "OFFICIAL", FeedKind.NSE_ANNOUNCEMENT.name, null, true, false, 0)
        val watchlist = dao<WatchlistDao> { name, _ -> if (name == "entries" || name == "entriesFrom") emptyList<Any>() else null }
        val screens = dao<ScreenResultDao> { name, _ -> if (name == "pruneOlderThan") 0 else null }
        return NewsRepository(
            articleDao = dao<ArticleDao> { name, args ->
                when (name) {
                    "clusterWindow", "existingIds" -> emptyList<Any>()
                    "count", "compactOlderThan", "pruneToHardFloor" -> 0
                    "insertStories" -> {
                        inserted += args[0].toString()
                        inserted += args[1].toString()
                        (args[0] as List<*>).map { 1L }
                    }
                    else -> null
                }
            },
            feedStateDao = dao<FeedStateDao> { _, _ -> null },
            fetcher = FeedFetcher(client),
            feedDao = dao<FeedDao> { name, _ -> if (name == "all") listOf(feed) else null },
            watchlistDao = watchlist,
            notifiedDao = dao<NotifiedDao> { name, _ -> if (name == "pruneOlderThan") 0 else null },
            calendarDao = dao<CalendarDao> { name, _ -> if (name == "pruneOlderThan") 0 else null },
            screenDao = screens,
            positionRows = PositionRows(watchlist, screens, isAdopted = { true }, setAdopted = {}),
            muteDao = dao<MuteDao> { _, _ -> null },
            symbolAlertDao = dao<SymbolAlertDao> { _, _ -> null },
            feedPreferences = feedPreferences(),
            clock = { NOW },
            filingRows = watch,
        )
    }

    private fun words() = WordAlertRepository(FakePreferences(), folder.root.resolve("word_matches"), { setOf("TCS") }, { NOW - 3_600_000 })

    @Test fun `a filing the feed drops, its words past the cut, is still found`() = runBlocking {
        val words = words()
        words.add("special window", false)
        repository(words::read).refresh()
        val match = words.matches.value.single()
        assertEquals("Newspaper Publication", match.subject)
        assertEquals("It names a special window for shares.", match.sentence)
        assertTrue(match.ring)
        assertTrue(inserted.isNotEmpty())
        assertTrue(inserted.none { "Newspaper" in it })
    }

    @Test fun `with no word saved the feed stores exactly what it did`() = runBlocking {
        repository { _, _ -> }.refresh()
        val before = inserted.toList()
        inserted.clear()
        var asked = false
        val words = WordAlertRepository(FakePreferences(), folder.root.resolve("none"), { asked = true; emptySet() }, { NOW })
        repository(words::read).refresh()
        assertEquals(before, inserted)
        assertTrue(before.isNotEmpty())
        assertEquals(false, asked)
        assertEquals(false, folder.root.resolve("none").exists())
    }

    private companion object {
        /** 28 December 2026, 13:00 in India. */
        const val NOW = 1_798_443_000_000L
    }
}
