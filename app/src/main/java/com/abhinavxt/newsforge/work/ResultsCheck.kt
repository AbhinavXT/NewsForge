package com.abhinavxt.newsforge.work

import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.mute.MuteRules
import com.abhinavxt.newsforge.core.notify.AlertSettings
import com.abhinavxt.newsforge.core.notify.CompanyAlertLevel
import com.abhinavxt.newsforge.core.notify.NotificationPolicy
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.research.QuarterFigures
import com.abhinavxt.newsforge.core.research.ResultFigures
import com.abhinavxt.newsforge.core.research.ResultsSchedule
import com.abhinavxt.newsforge.core.scan.ResultsMeeting
import com.abhinavxt.newsforge.data.ResultsCheckOutcome
import com.abhinavxt.newsforge.data.ResultsRepository
import com.abhinavxt.newsforge.di.AppContainer
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.time.ZonedDateTime

/**
 * Looks for the new quarter of followed and held companies around their results dates, and tells of it once.
 * [state] remembers when each was asked about, whose quarter is in, and whose was told of.
 */
internal class ResultsCheck(
    private val repository: ResultsRepository,
    private val state: SharedPreferences,
    private val post: (symbol: String, title: String, text: String) -> Boolean,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun fetch(followed: Set<String>, meetings: Map<String, List<ResultsMeeting>>, reported: Map<String, Long>) {
        repository.load()
        val quarter = repository.ended().toString()
        val due = ResultsSchedule.due(
            followed, meetings, reported,
            asked = { state.getLong(ASKED + it, 0L) },
            done = { state.getString(DONE + it, null) == quarter },
            nowMillis = clock(),
            // A standalone filing still waiting for the group's.
            pressing = { symbol -> newest(symbol)?.let { !it.consolidated && it.quarterEnd.toString() == quarter } == true },
        )
        withTimeoutOrNull(FETCH_LIMIT_MS) {
            // Busy ones come first, so running out of the other requests stops none of them.
            for ((symbol, hourly) in due) {
                // Noted before asking, so one that never answers waits its turn like the rest.
                state.edit().putLong(ASKED + symbol, clock()).apply()
                val outcome = repository.check(symbol, hourly)
                // NSE is not answering, or the day's requests are used up: the rest keep their turn.
                if (outcome == ResultsCheckOutcome.FAILED) break
                if (outcome != ResultsCheckOutcome.HELD) continue
                // A group's results can be listed minutes after the company's own: look once more later.
                val now = newest(symbol) ?: continue
                if (now.consolidated || clock() - now.filedMillis() >= SETTLED_MS) state.edit().putString(DONE + symbol, quarter).apply()
            }
        }
    }

    /**
     * One notice for each company's quarter. One held back by quiet hours goes on a later run; one the reader
     * has turned off or muted is passed over for good, so turning it back on releases no backlog.
     */
    suspend fun notify(
        followed: Set<String>,
        on: Boolean,
        settings: AlertSettings,
        armedAt: Long,
        muted: (symbol: String, title: String) -> Boolean,
    ) {
        repository.load()
        val nowMillis = clock()
        for (symbol in followed) {
            val now = newest(symbol) ?: continue
            val filed = now.filedMillis()
            if (nowMillis - filed > FRESH_MS || filed < armedAt) continue
            val quarter = now.quarterEnd.toString()
            if (state.getString(SENT + symbol, null) == quarter) continue
            val title = "$symbol results filed"
            if (!settings.enabled || !on || muted(symbol, title)) {
                state.edit().putString(SENT + symbol, quarter).apply()
                continue
            }
            if (NotificationPolicy.isQuiet(nowMillis, settings)) continue
            // The group's figures may be minutes behind the company's own, and only one notice goes.
            if (!now.consolidated && nowMillis - filed < SETTLED_MS) continue
            val yearAgo = repository.book.value[symbol].orEmpty().firstOrNull {
                it.consolidated == now.consolidated && it.quarterEnd.year == now.quarterEnd.year - 1 && it.quarterEnd.month == now.quarterEnd.month
            }
            // A year-ago filing that did not come the first time is waited for a while.
            if (yearAgo == null && state.getString(DONE + symbol, null) != quarter && nowMillis - filed < SETTLED_MS) continue
            val said = ResultFigures.notificationLine(ResultFigures.compare(now, yearAgo))
            val line = if (yearAgo == null) "$said, year-ago not available" else said
            val text = if (now.consolidated) line else "$line (standalone)"
            if (post(symbol, title, text)) state.edit().putString(SENT + symbol, quarter).apply()
        }
    }

    /** The newest quarter held, the group's where both are. */
    private fun newest(symbol: String): QuarterFigures? =
        repository.book.value[symbol].orEmpty().maxWithOrNull(compareBy({ it.quarterEnd }, { it.consolidated }))

    private fun QuarterFigures.filedMillis() = ZonedDateTime.of(filedAt, MarketClock.ZONE).toInstant().toEpochMilli()

    companion object {
        const val PREFERENCES = "results_check"
        private const val ASKED = "asked:"
        private const val DONE = "done:"
        private const val SENT = "sent:"

        /** A filing older than this is not news. */
        const val FRESH_MS = 3L * 24 * 60 * 60 * 1000
        private const val SETTLED_MS = 2L * 60 * 60 * 1000
        private const val FETCH_LIMIT_MS = 60_000L
    }
}

/** The sync's step: fetch what is due, then tell of what is new. */
internal suspend fun checkResults(container: AppContainer) {
    val news = container.repository
    val followed = news.watchlistSymbols().keys + container.holdingsRepository.symbols()
    if (followed.isEmpty()) return
    val check = container.resultsCheck
    check.fetch(followed, news.resultsMeetings().first(), news.resultsReportedSince(System.currentTimeMillis() - ResultsCheck.FRESH_MS))
    val preferences = container.alertPreferences
    val mutes = news.muteRulesNow()
    val levels = news.alertLevelsNow()
    check.notify(followed, preferences.resultsNotify, preferences.settings(), preferences.armedAt) { symbol, title ->
        levels[symbol] == CompanyAlertLevel.SILENT || MuteRules.isMuted("", title, listOf(symbol), mutes)
    }
}
