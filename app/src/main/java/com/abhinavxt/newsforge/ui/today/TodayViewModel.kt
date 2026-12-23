package com.abhinavxt.newsforge.ui.today

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.calendar.MarketDates
import com.abhinavxt.newsforge.core.market.BlockDeal
import com.abhinavxt.newsforge.core.market.BulkDeal
import com.abhinavxt.newsforge.core.market.DerivativesDay
import com.abhinavxt.newsforge.core.market.ExchangePulse
import com.abhinavxt.newsforge.core.market.FuturesOi
import com.abhinavxt.newsforge.core.market.GamePlanCard
import com.abhinavxt.newsforge.core.market.GamePlans
import com.abhinavxt.newsforge.core.market.InstitutionalFlow
import com.abhinavxt.newsforge.core.market.MarketMoods
import com.abhinavxt.newsforge.core.market.MoodReading
import com.abhinavxt.newsforge.core.market.PreOpenRow
import com.abhinavxt.newsforge.core.market.PreOpenSnapshot
import com.abhinavxt.newsforge.core.market.TradeFlags
import com.abhinavxt.newsforge.core.plan.Journal
import com.abhinavxt.newsforge.core.plan.SetupStats
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.MarketMovers
import com.abhinavxt.newsforge.data.CandleRepository
import com.abhinavxt.newsforge.data.MarketDataRepository
import com.abhinavxt.newsforge.data.NewsRepository
import com.abhinavxt.newsforge.data.QuoteRepository
import com.abhinavxt.newsforge.data.TradingPreferences
import com.abhinavxt.newsforge.data.TradingSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** A pre-open gapper with the story behind it, if any arrived since the last close. */
data class Gapper(val row: PreOpenRow, val headline: String?, val followed: Boolean)

/** A followed stock as the exchange sees it right now. */
data class LiveRow(
    val symbol: String,
    val last: Double,
    val changePercent: Double?,
    val aboveVwap: Boolean?,
    val relativeVolume: Double?,
    /** Share of the resting book on the buy side, 0–1. */
    val buyShare: Double?,
    val deliveryToday: Double?,
)

/** A followed stock's last-session delivery, with that session's move. */
data class DeliveryRow(val symbol: String, val deliveryPercent: Double, val changePercent: Double?)

data class TodayUiState(
    val mood: MoodReading? = null,
    val flows: List<InstitutionalFlow> = emptyList(),
    val vix: Double? = null,
    val preOpen: PreOpenSnapshot? = null,
    val gappers: List<Gapper> = emptyList(),
    val movers: MarketMovers? = null,
    val plans: List<GamePlanCard> = emptyList(),
    val blockDeals: List<BlockDeal> = emptyList(),
    val delivery: List<DeliveryRow> = emptyList(),
    val live: List<LiveRow> = emptyList(),
    val cue: com.abhinavxt.newsforge.core.quote.OvernightCue? = null,
    /** The exchange's whole-market read. */
    val pulse: ExchangePulse? = null,
    val derivatives: DerivativesDay? = null,
    /** Followed stocks' futures, the biggest open-interest moves first. */
    val followedFutures: List<FuturesOi> = emptyList(),
    /** The latest bulk and block deals in followed stocks. */
    val followedDeals: List<BulkDeal> = emptyList(),
    val deliveryDate: String? = null,
    val settings: TradingSettings = TradingSettings(),
    val openTrades: Int = 0,
    val setupStats: List<SetupStats> = emptyList(),
    val refreshing: Boolean = false,
    val nowMillis: Long = System.currentTimeMillis(),
)

/**
 * The trading day on one screen: is it a day for longs, what is gapping and why, and the
 * levels for each followed stock before the bell.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TodayViewModel(
    private val news: NewsRepository,
    private val quotes: QuoteRepository,
    private val candles: CandleRepository,
    private val market: MarketDataRepository,
    private val trading: TradingPreferences,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {

    private val refreshing = MutableStateFlow(false)

    private val followed = news.watchlist().map { it.toSet() }.distinctUntilChanged()

    /** Stories on followed names and gappers from the last two days, newest first. */
    private val stories = combine(followed, market.preOpenSnapshot()) { f, p ->
        (f + p?.gappers().orEmpty().map { it.symbol }).sorted()
    }.distinctUntilChanged().flatMapLatest { symbols ->
        if (symbols.isEmpty()) flowOf(emptyList()) else news.stories(symbols)
    }.map { list ->
        list.map { GamePlans.Story(it.article.title, it.article.publishedAt, it.article.symbols) }
    }

    private val daily = followed.flatMapLatest { candles.dailySeries(it) }

    private val plans = combine(
        followed, daily, market.preOpenSnapshot(), stories,
        combine(news.upcomingEvents(), market.tradeFlags()) { e, f -> e to f },
    ) { symbols, bars, preOpen, storyList, (events, flags) ->
        GamePlans.build(symbols, bars, preOpen, storyList, events + MarketDates.upcoming(clock()), flags, clock())
    }.flowOn(Dispatchers.Default)

    private val marketPart = combine(
        combine(quotes.breadth(), market.pulse()) { b, p -> b to p?.stats },
        quotes.movers(), market.moodInputs(), market.blockDeals(), market.overnightCue(),
    ) { (breadth, wide), movers, mood, deals, cue ->
        // Before the open the index's change is yesterday's; Gift Nifty is today's cue.
        val preOpen = MarketClock.phase(clock()) == com.abhinavxt.newsforge.core.rank.MarketPhase.PRE_OPEN
        val reading = MarketMoods.read(
            MarketMoods.Inputs(
                // The index universe first; the whole exchange when no quote fetch has run.
                advances = (breadth?.advances ?: wide?.advances)?.takeUnless { preOpen },
                declines = (breadth?.declines ?: wide?.declines)?.takeUnless { preOpen },
                niftyChangePercent = (movers?.indexChangePercent ?: breadth?.medianChangePercent)?.takeUnless { preOpen },
                giftNiftyChangePercent = cue?.giftNiftyChangePercent,
                vix = mood?.vix,
                vixChangePercent = mood?.vixChange,
                fiiNetCrore = mood?.flows?.let(com.abhinavxt.newsforge.core.market.InstitutionalFlows::fiiNet),
            )
        )
        TodayUiState(
            mood = reading,
            flows = mood?.flows.orEmpty(),
            vix = mood?.vix,
            movers = movers,
            blockDeals = deals,
            cue = cue,
        )
    }

    private val livePart = combine(followed, quotes.quotes(), market.snapshots()) { f, book, snaps ->
        f.mapNotNull { symbol ->
            val quote = book[symbol] ?: return@mapNotNull null
            val last = quote.ltp ?: return@mapNotNull null
            LiveRow(
                symbol = symbol,
                last = last,
                changePercent = quote.changePercent,
                aboveVwap = quote.aboveVwap,
                relativeVolume = quote.relativeVolume,
                buyShare = snaps[symbol]?.buyShare,
                deliveryToday = snaps[symbol]?.deliveryPercent,
            )
        }.sortedByDescending { it.relativeVolume ?: 0.0 }
    }

    private val exchangePart = combine(market.pulse(), market.derivatives(), followed) { pulse, day, f ->
        val futures = f.mapNotNull { day.futures[it] }
            .sortedByDescending { kotlin.math.abs(it.oiChangePercent ?: 0.0) }
        val deals = day.bulkDeals.filter { it.symbol in f }
        TodayUiState(
            pulse = pulse,
            derivatives = day.takeIf { it.fetchedAtMillis > 0 },
            followedFutures = futures,
            followedDeals = deals,
        )
    }

    private val preOpenPart = combine(market.preOpenSnapshot(), stories, followed) { snapshot, storyList, f ->
        val since = MarketClock.lastCloseMillis(clock())
        snapshot to snapshot?.gappers()?.map { row ->
            val headline = storyList.filter { row.symbol in it.symbols && it.publishedAt >= since }
                .maxByOrNull { it.publishedAt }?.title
            Gapper(row, headline, row.symbol in f)
        }.orEmpty()
    }

    private val deliveryPart = combine(followed, daily, market.tradeFlags()) { f, bars, flags ->
        f.mapNotNull { symbol ->
            val delivered = flags.delivery[symbol] ?: return@mapNotNull null
            val series = bars[symbol].orEmpty()
            val change = if (series.size >= 2) {
                val last = series[series.size - 1].close
                val prev = series[series.size - 2].close
                (last - prev) / prev * 100.0
            } else {
                null
            }
            DeliveryRow(symbol, delivered, change)
        }.sortedByDescending { it.deliveryPercent } to flags
    }

    val uiState: StateFlow<TodayUiState> = combine(
        combine(marketPart, livePart, exchangePart) { base, live, ex ->
            base.copy(
                live = live,
                pulse = ex.pulse,
                derivatives = ex.derivatives,
                followedFutures = ex.followedFutures,
                followedDeals = ex.followedDeals,
            )
        },
        preOpenPart, plans, deliveryPart,
        combine(trading.settings, trading.journal, refreshing) { s, j, r -> Triple(s, j, r) },
    ) { base, (snapshot, gappers), planList, (deliveryRows, flags: TradeFlags), (settings, journal, busy) ->
        base.copy(
            preOpen = snapshot,
            gappers = gappers,
            plans = planList,
            delivery = deliveryRows,
            deliveryDate = flags.deliveryDate,
            settings = settings,
            openTrades = journal.count { it.open },
            setupStats = Journal.stats(journal),
            refreshing = busy,
            nowMillis = clock(),
        )
    }
        .catch { emit(TodayUiState()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TodayUiState())

    init {
        refresh(force = false)
    }

    fun refresh(force: Boolean = true) {
        if (refreshing.value) return
        refreshing.value = true
        viewModelScope.launch {
            try {
                runCatching { market.refreshPreOpen() }
                runCatching { market.refreshCue(force) }
                runCatching { market.refreshMood(force) }
                runCatching { market.refreshBlockDeals() }
                runCatching { market.refreshPulse(force) }
                runCatching { quotes.refresh(news.pricedSymbols()) }
                runCatching { quotes.refreshLive(news.watchlistSymbols().keys, minGapMillis = if (force) 30_000L else 120_000L) }
                runCatching { market.refreshFlags(force) }
                runCatching { market.refreshDerivatives(force) }
                runCatching { candles.warm(news.watchlistSymbols().keys.toList(), max = WARM_ON_OPEN) }
            } finally {
                refreshing.value = false
            }
        }
    }

    fun setRisk(rupees: Double) = trading.update { it.copy(riskRupees = rupees) }
    fun setMaxCapital(rupees: Double) = trading.update { it.copy(maxCapital = rupees) }
    fun setLiveScanAlerts(on: Boolean) = trading.update { it.copy(liveScanAlerts = on) }
    fun setRangeBreakAlerts(on: Boolean) = trading.update { it.copy(rangeBreakAlerts = on) }
    fun setPreOpenAlert(on: Boolean) = trading.update { it.copy(preOpenAlert = on) }

    companion object {
        private const val WARM_ON_OPEN = 8

        fun factory(
            news: NewsRepository,
            quotes: QuoteRepository,
            candles: CandleRepository,
            market: MarketDataRepository,
            trading: TradingPreferences,
        ): ViewModelProvider.Factory = viewModelFactory {
            initializer { TodayViewModel(news, quotes, candles, market, trading) }
        }
    }
}
