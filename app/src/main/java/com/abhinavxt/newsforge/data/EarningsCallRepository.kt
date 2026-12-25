package com.abhinavxt.newsforge.data

import android.content.Context
import android.util.Log
import com.abhinavxt.newsforge.core.links.Filing
import com.abhinavxt.newsforge.core.research.EarningsCalls
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Claude's summary of one earnings call, with the filing it came from. */
data class CallSummary(val filedAtMillis: Long, val link: String, val text: String)

sealed interface CallResult {
    data class Ok(val summary: CallSummary) : CallResult
    data class Failed(val message: String) : CallResult
}

/** Reads a company's call transcripts from its NSE filings and has Claude summarise them, once per call. */
class EarningsCallRepository(
    context: Context,
    private val extras: MarketExtrasRepository,
    private val documents: FilingDocuments,
    private val assistant: AssistantRepository,
) {
    // Not the cache: each summary was paid for with the reader's key.
    private val folder = File(context.applicationContext.filesDir, "calls")

    suspend fun held(symbol: String): CallSummary? = withContext(Dispatchers.IO) {
        val lines = file(symbol).takeIf { it.exists() }?.readText()?.split('\n', limit = 3) ?: return@withContext null
        if (lines.size < 3) null else CallSummary(lines[0].toLongOrNull() ?: return@withContext null, lines[1], lines[2])
    }

    // Its own scope: leaving the page must not throw away an answer already being paid for.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val runState = MutableStateFlow<Map<String, CallResult?>>(emptyMap())

    /** The last run for each symbol since the app started; a null value is still reading. */
    val runs: StateFlow<Map<String, CallResult?>> = runState.asStateFlow()

    fun start(symbol: String) {
        val before = runState.getAndUpdate { it + (symbol to null) }
        if (symbol in before && before[symbol] == null) return
        scope.launch {
            val result = try {
                summarise(symbol)
            } catch (e: Exception) {
                Log.w("EarningsCall", "summary for $symbol failed", e)
                CallResult.Failed("Something went wrong reading that call. Try again.")
            }
            runState.update { it + (symbol to result) }
        }
    }

    /** The newest call's summary; asks Claude only when it has not been summarised before. */
    private suspend fun summarise(symbol: String): CallResult = withContext(Dispatchers.IO) {
        if (!documents.supported) return@withContext CallResult.Failed("This phone's Android version can't read text from PDFs.")
        val filings = extras.filings(symbol) ?: return@withContext CallResult.Failed("NSE did not answer. Try again in a minute.")
        val found = EarningsCalls.candidates(filings)
        val held = held(symbol)
        val (latest, text) = firstReadable(found, held?.link)
            ?: return@withContext CallResult.Failed("No readable transcript in the last two years of filings. Some companies only link to their website.")
        if (held != null && latest.link == held.link) return@withContext CallResult.Ok(held)
        val previous = firstReadable(found.filter { it.atMillis < latest.atMillis && !EarningsCalls.sameCall(it, latest) })?.second
        val question = ChatTurn(fromUser = true, text = EarningsCalls.question(symbol, previous != null))
        when (val answer = assistant.ask(listOf(question), EarningsCalls.data(text, previous))) {
            is AssistantAnswer.Failed -> CallResult.Failed(answer.message)
            is AssistantAnswer.Ok -> CallResult.Ok(
                CallSummary(latest.atMillis, latest.link!!, answer.text).also { s ->
                    folder.mkdirs()
                    file(symbol).writeText("${s.filedAtMillis}\n${s.link}\n${s.text}")
                },
            )
        }
    }

    /** The newest filing that holds a whole transcript rather than a letter about one. [known] needs no reading. */
    private suspend fun firstReadable(filings: List<Filing>, known: String? = null): Pair<Filing, String>? {
        for (f in filings.take(MAX_TRIES)) {
            if (f.link == known) return f to ""
            val text = documents.whole(f.link ?: continue) ?: continue
            if (text.length >= EarningsCalls.MIN_TRANSCRIPT_CHARS) return f to text
        }
        return null
    }

    private fun file(symbol: String) = File(folder, symbol.replace(Regex("[^\\w&-]"), "_") + ".txt")

    private companion object {
        const val MAX_TRIES = 4
    }
}
