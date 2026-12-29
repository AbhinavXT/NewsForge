package com.abhinavxt.newsforge.data

import android.content.Context
import com.abhinavxt.newsforge.core.calendar.MarketDates
import com.abhinavxt.newsforge.core.calendar.EventType
import com.abhinavxt.newsforge.core.links.LinkAlerts
import com.abhinavxt.newsforge.core.market.BriefStory
import com.abhinavxt.newsforge.core.market.DayMove
import com.abhinavxt.newsforge.core.market.EveningWrap
import com.abhinavxt.newsforge.core.market.InstitutionalFlows
import com.abhinavxt.newsforge.core.market.MorningBrief
import com.abhinavxt.newsforge.core.market.MorningBriefs
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.rank.MarketPhase
import com.abhinavxt.newsforge.core.scan.DaySwings
import com.abhinavxt.newsforge.core.scan.FallStory
import com.abhinavxt.newsforge.core.scan.MarketMoversBuilder
import com.abhinavxt.newsforge.core.tag.HeadlineKind
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import com.abhinavxt.newsforge.data.tag.SymbolDirectory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate

/** Builds the morning brief: which stocks to look at today, what happened to them, why, and what could follow. */
class MorningBriefRepository(
    context: Context,
    private val news: NewsRepository,
    private val market: MarketDataRepository,
    private val extras: MarketExtrasRepository,
    private val candles: CandleRepository,
    private val research: ResearchRepository,
    private val strength: StrengthRepository,
    private val holdings: HoldingsRepository,
    private val links: LinkRepository,
    private val directory: SymbolDirectory,
    private val lexicon: () -> SymbolLexicon,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val prefs = context.applicationContext.getSharedPreferences("morning_brief", Context.MODE_PRIVATE)
    private val state = MutableStateFlow<MorningBrief?>(null)
    val brief: StateFlow<MorningBrief?> = state.asStateFlow()

    private val notifyState = MutableStateFlow(prefs.getBoolean(KEY_NOTIFY, true))
    val notify: StateFlow<Boolean> = notifyState.asStateFlow()

    fun setNotify(on: Boolean) {
        prefs.edit().putBoolean(KEY_NOTIFY, on).apply()
        notifyState.value = on
    }

    var lastSentDay: Long
        get() = prefs.getLong(KEY_DAY, -1L)
        set(value) = prefs.edit().putLong(KEY_DAY, value).apply()

    private val building = Mutex()

    /** Whether the last brief put together had the exchange's prices. */
    @Volatile
    var pricesRead = false
        private set

    /**
     * Today's brief, reused for half an hour unless [force]; null when neither news nor prices could be read.
     *
     * @param bounces false skips the daily bars behind the bounce odds, for a caller that does not show them;
     *   what that builds is not kept.
     */
    suspend fun build(force: Boolean = false, bounces: Boolean = true): MorningBrief? = building.withLock {
        val now = clock()
        state.value?.takeIf { !force && now - it.builtAtMillis < MAX_AGE_MS }?.let { return@withLock it }
        val built = withContext(Dispatchers.Default) { assemble(now, bounces) }
        if (!bounces) return@withLock built
        built?.also {
            state.value = it
            // A list made during the session has already seen the moves it would be judged on.
            if (MarketClock.phase(now) != MarketPhase.OPEN) {
                val kept = EveningWrap.keepFocus(prefs.getString(KEY_FOCUS, null), it.day, it.focus.map { f -> f.symbol })
                prefs.edit().putString(KEY_FOCUS, kept).apply()
            }
        }
    }

    private val wrapNotifyState = MutableStateFlow(prefs.getBoolean(KEY_WRAP_NOTIFY, true))
    val wrapNotify: StateFlow<Boolean> = wrapNotifyState.asStateFlow()

    fun setWrapNotify(on: Boolean) {
        prefs.edit().putBoolean(KEY_WRAP_NOTIFY, on).apply()
        wrapNotifyState.value = on
    }

    var lastWrapDay: Long
        get() = prefs.getLong(KEY_WRAP_DAY, -1L)
        set(value) = prefs.edit().putLong(KEY_WRAP_DAY, value).apply()

    /** How today went, from the close until midnight; null at any other time or when NSE will not answer. */
    suspend fun wrap(): EveningWrap? = withContext(Dispatchers.Default) {
        val now = clock()
        if (MarketClock.phase(now) != MarketPhase.POST_CLOSE) return@withContext null
        val day = dayOf(now)
        val rows = guard { market.indexRows(INDEX) } ?: return@withContext null
        val moves = MarketMoversBuilder.all(rows, INDEX).associate { it.symbol to DayMove(it.last, it.changePercent) }.toMutableMap()
        val held = holdings.holdings.value
        for (s in held.map { it.symbol }.filter { it !in moves }.take(MAX_OUTSIDE)) {
            val q = guard { market.symbolQuote(s) } ?: continue
            val before = q.previousClose?.takeIf { it > 0 } ?: continue
            moves[s] = DayMove(q.ltp, (q.ltp / before - 1) * 100)
        }
        val mine = holdings.symbols() + guard { news.watchlistSymbols().keys }.orEmpty()
        val next = guard { news.upcomingEvents().first() }.orEmpty()
            .filter { it.symbol in mine && dayOf(it.dateMillis) in day.plusDays(1)..tradingDay(now) }.sortedBy { it.dateMillis }
        EveningWrap.of(day, MarketMoversBuilder.indexChange(rows, INDEX), EveningWrap.focusOf(prefs.getString(KEY_FOCUS, null), day), held, moves, next)
    }

    private suspend fun assemble(now: Long, bounces: Boolean): MorningBrief? = coroutineScope {
        val cueJob = async { guard { market.refreshCue(); market.overnightCue().value } }
        val moodJob = async { guard { market.refreshMood(); market.moodInputs().value } }
        val globalJob = async { guard { extras.refreshGlobal() }.orEmpty() }
        val rows = guard { market.indexRows(INDEX) }.orEmpty()
        val movers = MarketMoversBuilder.all(rows, INDEX).associateBy { it.symbol }
        pricesRead = movers.isNotEmpty()
        // NSE did not answer: today's brief with prices beats a newer one without them.
        if (movers.isEmpty()) state.value?.takeIf { b -> b.day == tradingDay(now) && b.focus.any { it.change != null } }?.let { return@coroutineScope it }

        val followed = guard { news.watchlistSymbols().keys }.orEmpty()
        val held = holdings.symbols()
        val since = MarketClock.lastCloseMillis(now)
        val stories = guard { news.stories().first() }.orEmpty().map { it.article }
            // A list of ten stocks to watch explains none of them.
            .filter { it.publishedAt >= since && it.symbols.size in 1..3 }
            .flatMap { a ->
                // A newspaper's summary mentions acquisitions and orders in passing; its headline says what the story is.
                val category = if (a.feedKind.isNse) a.category else HeadlineKind.of(a.title, null, namesCompany = true)
                val story = BriefStory(a.clusterId, a.title, a.summary, a.sourceName, a.link, a.publishedAt, category, a.outletCount, a.feedKind.isNse)
                a.symbols.map { it to story }
            }.groupBy({ it.first }, { it.second })
        if (movers.isEmpty() && stories.isEmpty()) return@coroutineScope null

        val day = tradingDay(now)
        val due = guard { news.upcomingEvents().first() }.orEmpty()
            .filter { dayOf(it.dateMillis) in day..day.plusDays(1) }
            .sortedBy { it.type != EventType.RESULTS }.distinctBy { it.symbol }.associateBy { it.symbol }
        val picked = MorningBriefs.focus(
            universe = movers.keys, followed = followed, held = held, stories = stories,
            moves = movers.mapValues { it.value.changePercent }, events = due,
            scores = strength.marketScores.value.filter { it.day >= day.minusDays(5).toString() }.associateBy { it.symbol },
        )
        val index = MarketMoversBuilder.indexChange(rows, INDEX) ?: 0.0
        val tied = links.links()
        val focus = picked.map { f ->
            async {
                val lead = f.stories.firstOrNull()
                val move = f.change ?: 0.0
                val why = if (kotlin.math.abs(move) >= MorningBriefs.MOVE_PERCENT) whyMoved(f.symbol, rising = move > 0) else null
                val bounce = movers[f.symbol]?.takeIf { bounces && move <= -DaySwings.FALL_PERCENT }?.let { m ->
                    // The bars may already hold the day being judged; the usual range must not include it.
                    val bars = guard { candles.dailyBars(f.symbol) }.orEmpty().filter { dayOf(it.openTimeMillis) < dayOf(since) }
                    val usual = DaySwings.averageRange(bars) ?: return@let null
                    val volume = DaySwings.averageVolume(bars) ?: return@let null
                    DaySwings.bounceChance(index, usual, (m.volume ?: 0L) / volume, m.placeInDay ?: 0.5)
                }
                val explained = f.copy(
                    points = lead?.let { guard { news.storyBrief(it.clusterId, it.title) }?.points }.orEmpty().take(2),
                    // The overnight story is already on the card.
                    why = why?.filter { w -> f.stories.none { it.link == w.link || it.title == w.title } },
                )
                explained.copy(
                    effects = MorningBriefs.effects(explained, bounce, lead?.takeIf { it.category in LinkAlerts.PARTNER_NEWS }?.let { LinkAlerts.partner(f.symbol, tied) }),
                )
            }
        }.awaitAll()
        val mood = moodJob.await()
        MorningBrief(
            day, now,
            MorningBriefs.market(
                cueJob.await()?.giftNiftyChangePercent, globalJob.await(),
                mood?.flows?.let(InstitutionalFlows::fiiNet),
                mood?.flows?.firstOrNull { it.category.contains("DII", ignoreCase = true) }?.netCrore,
                mood?.vix,
                MarketDates.upcoming(now).filter { dayOf(it.dateMillis) == day },
            ),
            focus,
        )
    }

    /** The app's own stories and the web's on why [symbol] moved, the likeliest explanation first. */
    suspend fun whyMoved(symbol: String, rising: Boolean = false): List<FallStory> {
        val own = guard { news.storiesForSymbol(symbol).first() }.orEmpty()
            .map { FallStory(it.article.title, it.article.sourceName, it.article.link, it.article.publishedAt) }
        val name = guard { directory.search(symbol, 1).firstOrNull()?.takeIf { it.symbol == symbol }?.name }
        val web = guard { research.webNews(symbol, name) }.orEmpty()
            // The search also returns stories about other companies.
            .filter { s -> s.title.contains(symbol, ignoreCase = true) || lexicon().match(s.title).let { it.isEmpty() || symbol in it } }
            .mapNotNull { s -> s.publishedAtMillis?.let { FallStory(s.title, s.source, s.link, it) } }
        return DaySwings.explain(own + web, clock(), rising = rising)
    }

    /** The session the brief is for: today until its close, then the next trading day. */
    private fun tradingDay(now: Long): LocalDate {
        val local = Instant.ofEpochMilli(now).atZone(MarketClock.ZONE)
        val from = if (local.toLocalTime() >= MarketClock.CLOSE_TIME) local.toLocalDate().plusDays(1) else local.toLocalDate()
        return (0L..10L).map(from::plusDays).firstOrNull(MarketClock::isTradingDay) ?: from
    }

    private fun dayOf(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    private suspend fun <T> guard(block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    private companion object {
        const val INDEX = "NIFTY 500"
        const val KEY_NOTIFY = "notify"
        const val KEY_DAY = "last_day"
        const val KEY_FOCUS = "focus"
        const val KEY_WRAP_NOTIFY = "wrap_notify"
        const val KEY_WRAP_DAY = "wrap_day"
        /** Holdings outside the index cost a request each. */
        const val MAX_OUTSIDE = 15
        const val MAX_AGE_MS = 30L * 60 * 1000
    }
}
