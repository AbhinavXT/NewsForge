package com.abhinavxt.newsforge

import android.app.Application
import com.abhinavxt.newsforge.data.CrashLog
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.work.DeskScheduler
import com.abhinavxt.newsforge.work.MarketWatchWorker
import com.abhinavxt.newsforge.work.SyncScheduler
import kotlinx.coroutines.launch
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking

class NewsForgeApp : Application() {

    lateinit var container: AppContainer
        private set

    val crashLog by lazy { CrashLog(this) }

    override fun onCreate() {
        super.onCreate()
        // First, so that it also has what goes wrong below.
        crashLog.install()
        container = AppContainer(this)
        // Left behind by the version that ran Python inside the app; nothing reads them now.
        thread(name = "old-files") {
            runBlocking { container.repository.adoptOldDeskRows() }
            for (old in listOf("chaquopy", "tickerforge")) filesDir.resolve(old).deleteRecursively()
            container.deskPreferences.forgetBridge()
        }
        // An edit to a saved scan that the last run did not finish.
        container.appScope.launch { container.finishScanEdits() }
        // Follows the pins from any screen, and catches up with a layout restored from a backup.
        container.appScope.launch {
            com.abhinavxt.newsforge.widget.ShortcutPublisher.keepInStep(this@NewsForgeApp, container.homePreferences.layout)
        }
        // Touched first: every clock check below and in the workers reads the list it loads.
        container.holidayRepository
        // Queues any scheduled command that is not queued: now, and when a restore adds one.
        container.appScope.launch {
            container.deskShortcuts.state.collect { DeskScheduler.ensure(this@NewsForgeApp, it.schedules) }
        }
        com.abhinavxt.newsforge.data.BacktestRepository.loadApplied(this)
        // Both are cheap: enqueueUniquePeriodicWork with KEEP is a no-op once scheduled,
        // and the one-off is what populates an empty store on first launch.
        // Registered at startup so the channels appear in system settings before the
        // first alert, and the user can pre-configure them.
        container.notifier.ensureChannels()
        SyncScheduler.ensureScheduled(this)
        SyncScheduler.syncNow(this)
        // Re-armed on every launch because the next start time is recomputed each
        // day; cancelled outright when switched off so nothing lingers.
        if (container.watchPreferences.enabled) {
            MarketWatchWorker.reschedule(this)
        } else {
            MarketWatchWorker.cancel(this)
        }
    }
}
