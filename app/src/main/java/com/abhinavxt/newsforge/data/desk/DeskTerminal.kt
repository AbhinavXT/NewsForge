package com.abhinavxt.newsforge.data.desk

import android.util.Log
import com.abhinavxt.newsforge.core.desk.DeskAnswer
import com.abhinavxt.newsforge.core.desk.DeskCommand
import com.abhinavxt.newsforge.core.desk.DeskCommands
import com.abhinavxt.newsforge.core.desk.DeskLine
import com.abhinavxt.newsforge.core.desk.DeskProblem
import com.abhinavxt.newsforge.core.desk.DeskReply
import com.abhinavxt.newsforge.core.desk.deskQuestion
import com.abhinavxt.newsforge.core.desk.DeskSchedules
import com.abhinavxt.newsforge.core.desk.DeskTag
import com.abhinavxt.newsforge.data.DeskRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.isActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

typealias DeskHandler = suspend (DeskLine.Run) -> DeskReply

data class DeskJob(val key: String, val line: String, val changing: Boolean, val progress: String? = null)

/** In a handler's context, for a long command to say how far it has got. */
class DeskProgress(val report: (String) -> Unit) : AbstractCoroutineContextElement(DeskProgress) {
    companion object Key : CoroutineContext.Key<DeskProgress>
}

/** Answers what is typed on the Desk tab, outliving the screen it was typed on. */
class DeskTerminal(
    private val log: DeskRepository,
    private val scope: CoroutineScope,
    private val handlers: () -> Map<DeskCommand, DeskHandler>,
    private val clock: () -> Long = System::currentTimeMillis,
    private val warn: (String) -> Unit = { Log.w("DeskTerminal", it) },
    private val limit: (DeskCommand) -> Long = { it.timeoutMillis },
) {
    /** Keys from here on are this run's; a question older than this has nobody left to answer it. */
    val startedAt: Long = clock()

    /** Leaves [State.WAITING] once: by Cancel, or by the change that can then no longer be cancelled. */
    private enum class State { WAITING, STOPPED, CHANGING }

    private class Waiting(val job: Job) {
        val state = AtomicReference(State.WAITING)
        val stopped: Boolean get() = state.get() == State.STOPPED
    }

    private val waiting = ConcurrentHashMap<String, Waiting>()
    private val changes = Mutex()
    /** Done when every changing command sent so far has finished. */
    private val lastChanging = AtomicReference<Job?>()

    private val jobs = MutableStateFlow(emptyList<DeskJob>())
    val running: StateFlow<List<DeskJob>> = jobs.asStateFlow()

    private val kept = MutableStateFlow(emptyMap<String, DeskAnswer>())
    /** Answers that must not be stored, by key; gone when the app closes. */
    val unstored: StateFlow<Map<String, DeskAnswer>> = kept.asStateFlow()

    fun send(line: String) {
        val text = line.trim()
        val parsed = DeskCommands.parse(text)
        if (parsed == DeskLine.Empty) return
        // Both taken here rather than in the coroutine, so that they follow the order of sending.
        val key = log.newKey()
        val done = Job().takeIf { (parsed as? DeskLine.Run)?.command?.changes == true }
        val earlier = done?.let { lastChanging.getAndSet(it) }
        val job = scope.launch(Dispatchers.Default) { answerLine(key, text, parsed, earlier, unattended = false) }
        if (done != null) {
            job.invokeOnCompletion {
                // A cancelled command must not let the next one past those still ahead of it.
                if (earlier == null) done.complete() else earlier.invokeOnCompletion { done.complete() }
            }
        }
    }

    /**
     * Runs [line] with nobody watching: never makes a change, reads nothing private, and files its
     * rows as scheduled. Null when stopped by Cancel. When the caller is cancelled, what [ifCancelled]
     * gives is filed as the answer, so that the question is not left without one.
     */
    suspend fun runScheduled(line: String, ifCancelled: () -> DeskAnswer? = { null }): DeskAnswer? {
        val text = line.trim()
        var answer: DeskAnswer? = null
        // A job of its own, so that Cancel on the row stops the command and not the caller.
        coroutineScope {
            launch(Dispatchers.Default) {
                answer = answerLine(log.newKey(), text, DeskCommands.parse(text), earlier = null, unattended = true, ifCancelled)
            }
        }
        return answer
    }

    /** Files the line, answers it and files the answer, in the current job. Null when stopped by Cancel. */
    private suspend fun answerLine(
        key: String,
        text: String,
        parsed: DeskLine,
        earlier: Job?,
        unattended: Boolean,
        ifCancelled: () -> DeskAnswer? = { null },
    ): DeskAnswer? {
        log.question(text, key, if (unattended) DeskTag.SCHEDULED else DeskTag.YOU)
        val entry = Waiting(currentCoroutineContext()[Job]!!)
        waiting[key] = entry
        jobs.update { it + DeskJob(key, text, changing = false) }
        try {
            val answer = try {
                val refusal = if (unattended) refusal(text, parsed) else null
                (refusal ?: reply(key, text, parsed, entry, earlier, unattended)).let { if (entry.stopped) STOPPED else it }
            } catch (e: Throwable) {
                when {
                    entry.stopped -> STOPPED
                    // Our own scope is going away: nothing can be filed.
                    e is CancellationException && !currentCoroutineContext().isActive -> {
                        ifCancelled()?.let { withContext(NonCancellable) { file(key, text, parsed, it, read = !unattended) } }
                        throw e
                    }
                    e is DeskProblem -> DeskAnswer(e.message.orEmpty())
                    else -> failed(parsed, e)
                }
            }
            withContext(NonCancellable) { file(key, text, parsed, answer, read = !unattended) }
            return answer.takeUnless { entry.stopped }
        } finally {
            waiting.remove(key)
            jobs.update { list -> list.filterNot { it.key == key } }
        }
    }

    /** What is not run unattended, asked before the handler is. */
    private fun refusal(text: String, line: DeskLine): DeskAnswer? {
        val why = DeskSchedules.problem(text)
            ?: "Not read in the background, so that no amounts are kept.".takeIf { (line as? DeskLine.Run)?.private == true }
        return why?.let(::DeskAnswer)
    }

    /** Stops a command that is still reading. Once a change has begun this does nothing. */
    fun cancel(key: String) {
        val entry = waiting[key] ?: return
        if (entry.state.compareAndSet(State.WAITING, State.STOPPED)) entry.job.cancel()
    }

    private suspend fun reply(key: String, text: String, line: DeskLine, entry: Waiting, earlier: Job?, unattended: Boolean): DeskAnswer = when (line) {
        is DeskLine.Unknown -> DeskAnswer(
            if (line.nearest == null && deskQuestion(text) != null) DeskCommands.NOT_A_COMMAND_ASK
            else DeskCommands.unknown(line.typed, line.nearest),
        )
        is DeskLine.Refused -> DeskAnswer(line.message)
        is DeskLine.Run -> run(key, line, entry, earlier, unattended)
        DeskLine.Empty -> error("Nothing typed")
    }

    private suspend fun run(key: String, line: DeskLine.Run, entry: Waiting, earlier: Job?, unattended: Boolean): DeskAnswer {
        val command = line.command
        if (command == DeskCommand.HELP) {
            val help = DeskCommands.help(handlers().keys + DeskCommand.HELP, line.rest.ifEmpty { null })
            return DeskAnswer(if (line.rest.isEmpty()) "$help\n${DeskCommands.ASK_HELP}" else help)
        }
        val handler = handlers()[command] ?: return DeskAnswer(DeskCommands.notReady(command))
        val millis = limit(command)
        val progress = DeskProgress { text -> jobs.update { list -> list.map { if (it.key == key) it.copy(progress = text) else it } } }
        val reply = withTimeoutOrNull(millis) { withContext(progress) { handler(line) } }
            ?: return DeskAnswer("`${command.word}`: no answer after ${span(millis)}, so it was stopped. Nothing was changed.")
        return when (reply) {
            is DeskReply.Say -> reply.answer
            is DeskReply.Change -> {
                // Never made with nobody watching, whatever the list of commands says.
                if (unattended) return DeskAnswer("`${command.word}` would change your data, so it was not run. Nothing was changed.")
                // Queued behind other changes it can still be cancelled.
                earlier?.join()
                changes.withLock {
                    if (!entry.state.compareAndSet(State.WAITING, State.CHANGING)) throw CancellationException()
                    jobs.update { list -> list.map { if (it.key == key) it.copy(changing = true) else it } }
                    withContext(NonCancellable) { make(command, reply) }
                }
            }
        }
    }

    private suspend fun make(command: DeskCommand, change: DeskReply.Change): DeskAnswer = try {
        change.make()
    } catch (e: DeskProblem) {
        throw e
    } catch (e: Throwable) {
        warn("${command.word} failed while changing: ${e.javaClass.simpleName}")
        DeskAnswer(
            "`${command.word}` failed partway, so the change may have been made. " +
                "Check `alerts`, `journal`, `paper` or `watchlist` before sending it again.",
        )
    }

    private suspend fun file(key: String, text: String, line: DeskLine, answer: DeskAnswer, read: Boolean) {
        val private = answer.private || (line as? DeskLine.Run)?.private == true
        if (private) kept.update { it + (key to answer) }
        log.answer(key, text, if (private) NOT_KEPT else answer, read)
    }

    /** The class and command word only: arguments and messages can name a holding. */
    private fun failed(line: DeskLine, e: Throwable): DeskAnswer {
        val word = (line as? DeskLine.Run)?.command?.word ?: "that"
        warn("$word failed: ${e.javaClass.simpleName}")
        return DeskAnswer("`$word` did not work. Try again.")
    }

    private fun span(millis: Long): String =
        if (millis >= 60_000) "${millis / 60_000} minutes" else "${millis / 1000} seconds"

    private companion object {
        val STOPPED = DeskAnswer("Stopped. Nothing was changed.")
        val NOT_KEPT = DeskAnswer(
            "Shown while the app was open, and not kept: this log is part of the phone's backup. Send it again to see it.",
        )
    }
}
