package com.abhinavxt.newsforge.work

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.abhinavxt.newsforge.NewsForgeApp
import kotlinx.coroutines.CancellationException

/**
 * The auto trader's learning, a piece at a time. It stops itself well inside WorkManager's ten
 * minutes; the next sync starts it again, and finished pieces are not redone.
 */
class LearnWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val trader = (applicationContext as NewsForgeApp).container.autoTrader
        try {
            trader.learnSome(System.currentTimeMillis() + RUN_MS)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The kind only: a message could name a stock the reader holds.
            Log.w("LearnWorker", "learning stopped: ${e.javaClass.simpleName}")
        }
        // Never a retry: its growing back-off would hold up the run the next sync asks for.
        return Result.success()
    }

    private companion object {
        const val RUN_MS = 8L * 60 * 1000
    }
}

object LearnScheduler {
    fun enqueue(context: Context) {
        val request = OneTimeWorkRequestBuilder<LearnWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("newsforge-auto-learn", ExistingWorkPolicy.KEEP, request)
    }
}
