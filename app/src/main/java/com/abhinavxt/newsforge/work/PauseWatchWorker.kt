package com.abhinavxt.newsforge.work

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.abhinavxt.newsforge.NewsForgeApp
import com.abhinavxt.newsforge.core.rank.MarketSchedule
import java.util.concurrent.TimeUnit

/**
 * The live watch between its two foreground segments: one tick from ordinary work, then the
 * next is queued, so the pause costs none of the foreground budget. Doze may hold a run back,
 * so "about every five minutes" is the most that can be promised.
 *
 * Its own unique name, so nothing here can replace the afternoon's foreground start.
 */
class PauseWatchWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val container = (applicationContext as NewsForgeApp).container
        if (!container.watchPreferences.enabled) return Result.success()
        if (MarketSchedule.isPaused(System.currentTimeMillis())) {
            // A failed tick must not end the chain.
            tolerate("PauseWatch", "tick") { runWatchTick(container) }
        }
        // Appended, not replacing: replacing would cancel this very run.
        if (container.watchPreferences.enabled) enqueue(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        return Result.success()
    }

    companion object {
        private const val UNIQUE_NAME = "newsforge-pause-watch"

        /** Keeps a run already queued or under way. */
        fun schedule(context: Context) = enqueue(context, ExistingWorkPolicy.KEEP)

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(UNIQUE_NAME)
        }

        private fun enqueue(context: Context, policy: ExistingWorkPolicy) {
            val request = OneTimeWorkRequestBuilder<PauseWatchWorker>()
                .setInitialDelay(MarketSchedule.millisUntilPauseCheck(System.currentTimeMillis()), TimeUnit.MILLISECONDS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(UNIQUE_NAME, policy, request)
        }
    }
}
