package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.data.db.ArticleDao
import com.abhinavxt.newsforge.data.db.ArticleEntity
import com.abhinavxt.newsforge.data.db.CalendarDao
import com.abhinavxt.newsforge.data.db.FeedDao
import com.abhinavxt.newsforge.data.db.FeedStateDao
import com.abhinavxt.newsforge.data.db.MuteDao
import com.abhinavxt.newsforge.data.db.NotifiedDao
import com.abhinavxt.newsforge.data.db.ScreenResultDao
import com.abhinavxt.newsforge.data.db.SymbolAlertDao
import com.abhinavxt.newsforge.data.db.WatchlistDao
import com.abhinavxt.newsforge.data.net.FeedFetcher
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Test
import java.lang.reflect.Proxy

/** What the alert policy is told of a stored row. */
class AlertCandidateNoiseTest {

    private inline fun <reified T> dao(crossinline answer: (String) -> Any?): T =
        Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { _, method, _ -> answer(method.name) ?: Unit } as T

    private fun repository(rows: List<ArticleEntity>): NewsRepository {
        val watchlist = dao<WatchlistDao> { if (it == "entries" || it == "entriesFrom") emptyList<Any>() else null }
        val screens = dao<ScreenResultDao> { null }
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val preferences = unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, FeedPreferences::class.java) as FeedPreferences
        FeedPreferences::class.java.getDeclaredField("prefs").apply { isAccessible = true }.set(preferences, FakePreferences())
        return NewsRepository(
            articleDao = dao<ArticleDao> { if (it == "alertCandidates") rows else null },
            feedStateDao = dao<FeedStateDao> { null },
            fetcher = FeedFetcher(OkHttpClient()),
            feedDao = dao<FeedDao> { null },
            watchlistDao = watchlist,
            notifiedDao = dao<NotifiedDao> { null },
            calendarDao = dao<CalendarDao> { null },
            screenDao = screens,
            positionRows = PositionRows(watchlist, screens, isAdopted = { true }, setAdopted = {}),
            muteDao = dao<MuteDao> { null },
            symbolAlertDao = dao<SymbolAlertDao> { null },
            feedPreferences = preferences,
            clock = { NOW },
            filingRows = { _, _ -> },
        )
    }

    private fun row(id: String, title: String, kind: String = "RSS", tier: String = "WIRE") = ArticleEntity(
        id, id, "feed", kind, title, null, "https://x.test/$id", "https://x.test/$id", "Wire", "REGULATORY", tier, NOW, NOW, true, "", "INFY",
    )

    @Test
    fun `a stored web notice is noise for its stock, and a filing or an incident is not`() = runBlocking {
        val notice = "Infosys closes trading window from June 30"
        val rows = listOf(
            row("web", notice),
            row("filing", "INFY — Trading Window", kind = "NSE_ANNOUNCEMENT", tier = "OFFICIAL"),
            row("incident", "Infosys hit by ransomware days before AGM"),
            row("news", "Infosys fined Rs 5 crore by SEBI"),
        )
        val got = repository(rows).alertCandidates(0, 0).associate { it.id to it.noiseFor }
        assertEquals(mapOf("web" to setOf("INFY"), "filing" to emptySet(), "incident" to emptySet(), "news" to emptySet()), got)
    }

    @Test
    fun `an incident under a short name is its company's, and a summary's aside is not`() = runBlocking {
        fun tagged(id: String, title: String, summary: String) = row(id, title).copy(summary = summary, symbols = "RELIANCE")
        val rows = listOf(
            tagged("short", "Reliance hit by ransomware attack", "Reliance Industries said its systems were attacked."),
            tagged("aside", "Retailer hit by ransomware attack", "The retailer competes with Reliance Industries."),
        )
        val got = repository(rows).alertCandidates(0, 0).associate { it.id to it.named }
        assertEquals(mapOf("short" to listOf("RELIANCE"), "aside" to emptyList()), got)
    }

    private companion object {
        const val NOW = 1_798_525_800_000L
    }
}
