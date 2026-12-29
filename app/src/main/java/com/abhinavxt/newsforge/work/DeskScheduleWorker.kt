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
                run = { line, stopped -> container.deskTerminal.runScheduled(line, stopped) },
                note = { key, title, body -> container.deskRepository.add(listOf(DeskNotice(key, DeskTag.SCHEDULED, title, body))) },
                quiet = { NotificationPolicy.isQuiet(System.currentTimeMillis(), container.alertPreferences.settings()) },
                notify = { title, text, reminder -> container.notifier.postScheduled(id, title, text, reminder) },
                queue = { schedule, due -> DeskScheduler.enqueue(applicationContext, schedule.id, due, ExistingWorkPolicy.KEEP) },
                // Replacing cancels this very run, which has nothing left to do.
                again = { schedule, due -> DeskScheduler.enqueue(applicationContext, schedule.id, due, ExistingWorkPolicy.REPLACE) },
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
    /** Null when the reader cancelled it. [stopped] gives what to file if the run itself is cancelled. */
    val run: suspend (line: String, stopped: () -> DeskAnswer?) -> DeskAnswer?,
    val note: suspend (key: String, title: String, body: String) -> Unit,
    val quiet: () -> Boolean,
    val notify: (title: String, text: String?, reminder: Boolean) -> Unit,
    /** Queues the run due then, unless it is queued already. */
    val queue: (DeskSchedule, Long) -> Unit,
    /** Queues the run now under way once more, in its own place. */
    val again: (DeskSchedule, Long) -> Unit,
    val warn: (String) -> Unit,
)

/** A run this much before its time is taken as on time. */
private const val EARLY_MILLIS = 60_000L

internal suspend fun deskScheduledRun(id: String, dueMillis: Long, steps: DeskRunSteps) {
    val schedule = steps.schedule(id)?.takeIf { it.on } ?: return
    val now = steps.now()
    // Queued before the time was changed: see that the right one is waiting, and do nothing else.
    if (DeskSchedules.minuteOf(dueMillis) != schedule.minuteOfDay) {
        if (DeskSchedules.valid(schedule)) steps.queue(schedule, DeskSchedules.nextRun(schedule.minuteOfDay, now))
        return
    }
    // Woken well early, as after a clock change: wait for the moment itself.
    if (dueMillis - now > EARLY_MILLIS) return steps.again(schedule, dueMillis)
    try {
        val done = steps.done(id)
        // Filed already, this one or a later one: a repeat only queues the next.
        if (done == null || done != dueMillis && done !in dueMillis..now) {
            val newest = DeskSchedules.newest(schedule.minuteOfDay, dueMillis, now)
            if (newest == dueMillis) {
                runDue(schedule, dueMillis, steps)
            } else {
                // Today's is still in time. Its own work runs it, so it cannot be run twice.
                if (DeskSchedules.due(dueMillis, now) == DeskSchedules.Due.LATE) {
                    steps.note(key(id, dueMillis), schedule.line.trim(), late(dueMillis, now))
                }
                steps.queue(schedule, newest)
            }
        }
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

private fun key(id: String, dueMillis: Long) = "scheduled#$id#$dueMillis"

private fun late(dueMillis: Long, now: Long) =
    "Not run: due ${moment(dueMillis, now)}, but it could not start until ${moment(now, dueMillis)}."

private suspend fun runDue(schedule: DeskSchedule, dueMillis: Long, steps: DeskRunSteps) {
    val key = key(schedule.id, dueMillis)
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
        DeskSchedules.Due.LATE -> note(late(dueMillis, now))
        DeskSchedules.Due.RUN -> if (run.private) {
            note("Due at ${moment(dueMillis, now)}. Not read in the background, so that no amounts are kept. Run it to see them.")
            if (!steps.quiet()) steps.notify(run.command.word, null, true)
        } else {
            val answer = steps.run(line) {
                // Saved before the work is cancelled, so an edit or a switch-off shows here; other stops say nothing.
                val current = steps.schedule(schedule.id)
                DeskAnswer("Stopped: the schedule was changed.").takeUnless { current == schedule }
            }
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

/** How the Desk tab tells [DeskScheduler] what the reader changed. */
class DeskScheduling(val set: (DeskSchedule) -> Unit, val remove: (id: String) -> Unit)

/**
 * One unique work for each schedule and due moment, never a chain: queueing the same run twice, as
 * after a process death, then changes nothing, and each run's delay is counted from now.
 */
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
        remove(context, schedule.id)
        if (schedule.on && DeskSchedules.valid(schedule)) {
            enqueue(context, schedule.id, next(schedule), ExistingWorkPolicy.REPLACE)
        }
    }

    fun remove(context: Context, id: String) {
        WorkManager.getInstance(context).cancelAllWorkByTag(tag(id))
    }

    private fun next(schedule: DeskSchedule) = DeskSchedules.nextRun(schedule.minuteOfDay, System.currentTimeMillis())

    private fun tag(id: String) = "newsforge-desk-$id"

    internal fun enqueue(context: Context, id: String, dueMillis: Long, policy: ExistingWorkPolicy) {
        val request = OneTimeWorkRequestBuilder<DeskScheduleWorker>()
            .setInitialDelay(maxOf(0, dueMillis - System.currentTimeMillis()), TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(ID to id, DUE to dueMillis))
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .addTag(tag(id))
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("${tag(id)}-$dueMillis", policy, request)
    }
}
