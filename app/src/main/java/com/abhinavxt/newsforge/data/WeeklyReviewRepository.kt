package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.ipo.IpoListing
import com.abhinavxt.newsforge.core.mute.MuteRule
import com.abhinavxt.newsforge.core.mute.MuteRules
import com.abhinavxt.newsforge.core.portfolio.PriceEvent
import com.abhinavxt.newsforge.core.portfolio.ShareEvents
import com.abhinavxt.newsforge.core.quote.Candle
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.ResultsMeeting
import com.abhinavxt.newsforge.core.summary.RungAlert
import com.abhinavxt.newsforge.core.summary.WeeklyReview
import com.abhinavxt.newsforge.core.summary.WeeklyReviewJson
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.work.watchedStocks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDate

/** What a review is built from. Every read is of what the phone already holds: none asks a site. */
interface WeeklySources {
    /** Followed stocks, and the shares held by symbol (0 for a holding without a quantity). */
    suspend fun stocks(): Pair<Set<String>, Map<String, Double>>

    suspend fun muteRules(): List<MuteRule>

    /** Stored daily bars, finished ones only. */
    suspend fun bars(symbols: Set<String>): Map<String, List<Candle>>

    suspend fun priceEvents(): List<PriceEvent>

    /** The notification log, oldest first. */
    suspend fun alerts(): List<RungAlert>

    suspend fun meetings(): Map<String, List<ResultsMeeting>>

    suspend fun dividends(): Map<String, ShareEvents>

    suspend fun ipos(): List<IpoListing>
}

class LiveWeeklySources(private val container: AppContainer) : WeeklySources {

    override suspend fun stocks(): Pair<Set<String>, Map<String, Double>> {
        val watched = watchedStocks(container).first()
        val quantities = container.holdingsRepository.holdings.value.associate { it.symbol.uppercase() to (it.quantity ?: 0.0) }
        return watched.followed to watched.held.associateWith { quantities[it] ?: 0.0 }
    }

    override suspend fun muteRules() = container.repository.muteRulesNow()

    override suspend fun bars(symbols: Set<String>) =
        container.candleRepository.dailySeries(symbols, windowMillis = BARS_MILLIS, finalOnly = true).first()

    override suspend fun priceEvents() = container.priceEventRepository.held()?.all.orEmpty()

    override suspend fun alerts() = withContext(Dispatchers.IO) {
        container.alertLogRepository.entries(0, Long.MAX_VALUE).map { RungAlert(it.at, it.type, it.symbols, it.title) }
    }

    override suspend fun meetings() = container.repository.resultsMeetings().first()

    override suspend fun dividends() = container.dividendRepository.held()?.bySymbol.orEmpty()

    override suspend fun ipos() = container.ipoRepository.cachedBoard()?.listings.orEmpty()

    private companion object {
        /** The week, the one before it, and room for holidays and a gap to adjust. */
        const val BARS_MILLIS = 45L * 24 * 60 * 60 * 1000
    }
}

/**
 * The weekly review: built from [sources], the last one built kept in [dir] with the week
 * last notified and the day the alert log began.
 */
class WeeklyReviewRepository(
    private val dir: File,
    private val sources: WeeklySources,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val reviewFile = File(dir, "weekly_review.json")
    private val sentFile = File(dir, "weekly_review_sent.txt")
    private val sinceFile = File(dir, "weekly_review_since.txt")

    /** Kept in memory too, so that a full disk does not repeat the notification at every sync. */
    @Volatile
    private var sent: LocalDate? = null

    /** The worker and the screen may both build one: the later build is the one kept. */
    private val building = Mutex()

    /** The review of the latest finished week as the phone has it now, which is also kept for [saved]. */
    suspend fun refresh(): WeeklyReview = building.withLock {
        val (followed, holdings) = sources.stocks()
        val stocks = followed + holdings.keys
        val alerts = sources.alerts()
        val mutes = sources.muteRules()
        val review = WeeklyReview.build(
            nowMillis = clock(),
            followed = followed,
            holdings = holdings,
            bars = if (stocks.isEmpty()) emptyMap() else sources.bars(stocks),
            priceEvents = sources.priceEvents(),
            alerts = alerts,
            meetings = sources.meetings(),
            dividends = sources.dividends(),
            ipos = sources.ipos(),
            alertsSince = logStart(alerts.firstOrNull()?.at),
            muted = stocks.filterTo(HashSet()) { MuteRules.isMuted("", "", listOf(it), mutes) },
        )
        withContext(Dispatchers.IO) { write(reviewFile, WeeklyReviewJson.encode(review)) }
        review
    }

    /** The last review built; null when there is none that can be read. */
    suspend fun saved(): WeeklyReview? = withContext(Dispatchers.IO) { read(reviewFile)?.let(WeeklyReviewJson::decode) }

    /** Whether [saved] is to be built again; reads only what the phone holds. */
    suspend fun outdated(saved: WeeklyReview?): Boolean {
        // The stocks are only asked for when the saved review has none.
        val hasStocksNow = saved?.hasStocks == false && sources.stocks().let { (followed, held) -> followed.isNotEmpty() || held.isNotEmpty() }
        return WeeklyReview.outdated(saved, clock(), hasStocksNow)
    }

    /** Writes down today as the day the alert log began, once. Called at every sync, so it only looks for the file. */
    suspend fun noteLogStart() = withContext(Dispatchers.IO) {
        if (!sinceFile.exists()) write(sinceFile, day(clock()).toString())
    }

    /** The day the alert log began: the one noted, or the day of the [oldest] entry when that is earlier. */
    suspend fun logStart(oldest: Long? = null): LocalDate = withContext(Dispatchers.IO) {
        val noted = read(sinceFile)?.let(::date) ?: day(clock()).also { write(sinceFile, it.toString()) }
        minOf(noted, oldest?.let(::day) ?: noted)
    }

    /** The Monday of the week last notified. */
    suspend fun lastSent(): LocalDate? = sent ?: withContext(Dispatchers.IO) { read(sentFile)?.let(::date) }

    suspend fun markSent(week: LocalDate) {
        sent = week
        withContext(Dispatchers.IO) { write(sentFile, week.toString()) }
    }

    private fun day(millis: Long): LocalDate = Instant.ofEpochMilli(millis).atZone(MarketClock.ZONE).toLocalDate()

    private fun date(text: String): LocalDate? = runCatching { LocalDate.parse(text.trim()) }.getOrNull()

    private fun read(file: File): String? = try {
        if (file.exists()) file.readText() else null
    } catch (_: IOException) {
        null
    }

    private fun write(to: File, text: String) {
        try {
            to.parentFile?.mkdirs()
            val part = File.createTempFile(to.name, ".part", to.parentFile)
            part.writeText(text)
            if (!part.renameTo(to)) part.delete()
        } catch (_: IOException) {
            // The review can be built again.
        }
    }
}
