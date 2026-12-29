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
import androidx.work.workDataOf
import com.abhinavxt.newsforge.NewsForgeApp
import com.abhinavxt.newsforge.core.desk.DeskAnswer
import com.abhinavxt.newsforge.core.desk.DeskCommands
import com.abhinavxt.newsforge.core.desk.DeskLine
import com.abhinavxt.newsforge.core.desk.DeskNotice
import com.abhinavxt.newsforge.core.desk.DeskSchedule
import com.abhinavxt.newsforge.core.desk.DeskSchedules
import com.abhinavxt.newsforge.core.desk.DeskTag
import com.abhinavxt.newsforge.core.desk.DeskTopic
import com.abhinavxt.newsforge.core.notify.NotificationPolicy
import com.abhinavxt.newsforge.core.rank.MarketClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * One scheduled Desk command: run at about its time, then the next run is queued. Android may
 * hold it back, so "about" is all that can be promised.
 */
class DeskScheduleWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val id = inputData.getString(DeskScheduler.ID) ?: return Result.success()
        val container = (applicationContext as NewsForgeApp).container
        val shortcuts = container.deskShortcuts
        deskScheduledRun(
            id,
            inputData.getLong(DeskScheduler.DUE, 0),
            DeskRunSteps(
                schedule = { wanted -> shortcuts.state.value.schedules.firstOrNull { it.id == wanted } },
                now = System::currentTimeMillis,
                done = shortcuts::done,
                markDone = shortcuts::markDone,
                run = { container.deskTerminal.runScheduled(it) },
                note = { key, title, body -> container.deskRepository.add(listOf(DeskNotice(key, DeskTag.SCHEDULED, title, body))) },
                quiet = { NotificationPolicy.isQuiet(System.currentTimeMillis(), container.alertPreferences.settings()) },
                notify = { title, text, reminder -> container.notifier.postScheduled(id, title, text, reminder) },
                queue = { schedule, due -> DeskScheduler.enqueue(applicationContext, schedule.id, due, ExistingWorkPolicy.APPEND_OR_REPLACE) },
                warn = { Log.w("DeskSchedule", it) },
            ),
        )
        return Result.success()
    }
}

/** What a scheduled run does to the world, so that its decisions can be tested without it. */
internal class DeskRunSteps(
    val schedule: (String) -> DeskSchedule?,
    val now: () -> Long,
    val done: (String) -> Long?,
    val markDone: (String, Long) -> Unit,
    /** Null when the reader cancelled it. */
    val run: suspend (String) -> DeskAnswer?,
    val note: suspend (key: String, title: String, body: String) -> Unit,
    val quiet: () -> Boolean,
    val notify: (title: String, text: String?, reminder: Boolean) -> Unit,
    val queue: (DeskSchedule, Long) -> Unit,
    val warn: (String) -> Unit,
)

/** A run this much before its time is taken as on time. */
private const val EARLY_MILLIS = 60_000L

internal suspend fun deskScheduledRun(id: String, dueMillis: Long, steps: DeskRunSteps) {
    val schedule = steps.schedule(id)?.takeIf { it.on } ?: return
    // Woken well early, as after a clock change: wait for the moment itself.
    if (dueMillis - steps.now() > EARLY_MILLIS) return steps.queue(schedule, dueMillis)
    try {
        // A run already filed, repeated because the process died, only queues the next.
        if (steps.done(id) != dueMillis) runDue(schedule, dueMillis, steps)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        // A failed run must not end the chain. The class only: a message could name a holding.
        steps.warn("scheduled run failed: ${e.javaClass.simpleName}")
    }
    currentCoroutineContext().ensureActive()
    // Read again: it may have been edited, switched off or removed while the command ran.
    val current = steps.schedule(id)?.takeIf { it.on && DeskSchedules.valid(it) } ?: return
    steps.queue(current, DeskSchedules.nextRun(current.minuteOfDay, maxOf(steps.now(), dueMillis)))
}

private suspend fun runDue(schedule: DeskSchedule, dueMillis: Long, steps: DeskRunSteps) {
    val key = "scheduled#${schedule.id}#$dueMillis"
    val line = schedule.line.trim()
    val now = steps.now()
    suspend fun note(body: String) {
        steps.note(key, line, body)
        steps.markDone(schedule.id, dueMillis)
    }
    // Asked again here: an update can take a command off the list after it was saved.
    DeskSchedules.problem(line)?.let { return note("Not run: $it") }
    val run = DeskCommands.parse(line) as? DeskLine.Run ?: return
    when (DeskSchedules.due(dueMillis, now)) {
        DeskSchedules.Due.SHUT -> Unit
        DeskSchedules.Due.LATE -> note("Not run: due ${moment(dueMillis, now)}, but it could not start until ${moment(now, dueMillis)}.")
        DeskSchedules.Due.RUN -> if (run.private) {
            note("Due at ${moment(dueMillis, now)}. Not read in the background, so that no amounts are kept. Run it to see them.")
            if (!steps.quiet()) steps.notify(run.command.word, null, true)
        } else {
            val answer = steps.run(line)
            steps.markDone(schedule.id, dueMillis)
            if (answer != null && !steps.quiet()) {
                // A trade command's arguments can be amounts, so its title is the word alone.
                val title = if (run.command.topic == DeskTopic.TRADES) run.command.word else line
                steps.notify(title, DeskSchedules.shadeText(run, answer), false)
            }
        }
    }
}

private val clockTime = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
private val dayAndTime = DateTimeFormatter.ofPattern("HH:mm 'on' d MMM", Locale.ENGLISH)

/** "09:10", with the date when [other] is on another day. */
private fun moment(millis: Long, other: Long): String {
    fun at(value: Long): ZonedDateTime = Instant.ofEpochMilli(value).atZone(MarketClock.ZONE)
    val time = at(millis)
    return time.format(if (time.toLocalDate() == at(other).toLocalDate()) clockTime else dayAndTime)
}

/** One unique work per schedule, so that an edit to one leaves a run of another alone. */
object DeskScheduler {
    internal const val ID = "id"
    internal const val DUE = "due"

    /** Queues what is not queued already: at app start and after a restore. */
    fun ensure(context: Context, schedules: List<DeskSchedule>) {
        schedules.filter { it.on && DeskSchedules.valid(it) }.take(DeskSchedules.MAX).forEach {
            // Never replacing: a run under way may be what started the process.
            enqueue(context, it.id, next(it), ExistingWorkPolicy.KEEP)
        }
    }

    /** After an add or an edit. */
    fun set(context: Context, schedule: DeskSchedule) {
        if (schedule.on && DeskSchedules.valid(schedule)) {
            enqueue(context, schedule.id, next(schedule), ExistingWorkPolicy.REPLACE)
        } else {
            remove(context, schedule.id)
        }
    }

    fun remove(context: Context, id: String) {
        WorkManager.getInstance(context).cancelUniqueWork(name(id))
    }

    private fun next(schedule: DeskSchedule) = DeskSchedules.nextRun(schedule.minuteOfDay, System.currentTimeMillis())

    private fun name(id: String) = "newsforge-desk-$id"

    internal fun enqueue(context: Context, id: String, dueMillis: Long, policy: ExistingWorkPolicy) {
        val request = OneTimeWorkRequestBuilder<DeskScheduleWorker>()
            .setInitialDelay(maxOf(0, dueMillis - System.currentTimeMillis()), TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(ID to id, DUE to dueMillis))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(name(id), policy, request)
    }
}
