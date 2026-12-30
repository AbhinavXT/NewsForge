package com.abhinavxt.newsforge.core.crash

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** One time the app closed by itself. */
data class CrashNote(
    val atMillis: Long,
    /** What sort of end it was, in words. */
    val kind: String,
    /** What the system said of it, if anything. */
    val description: String? = null,
    /** Where in the code it happened, if known. */
    val trace: String? = null,
)

/** The text a reader copies after a crash: enough to find the fault, and nothing of their account. */
object CrashReport {

    /** The most crashes, and the most text, one report holds: it has to fit in a pasted message. */
    const val MAX_NOTES = 4
    private const val MAX_TRACE = 5_000
    private const val FRAMES = 40

    /** An exception the app wrote down and the system's record of the same end lie this close together. */
    private const val SAME_END_MS = 30_000L

    /** @return null when there is nothing to report. */
    fun text(app: String, phone: String, notes: List<CrashNote>, zone: ZoneId = ZoneId.systemDefault()): String? {
        if (notes.isEmpty()) return null
        val time = TIME.withZone(zone)
        return notes.sortedByDescending { it.atMillis }.take(MAX_NOTES).joinToString("\n\n", prefix = "$app\n$phone\n\n") { note ->
            listOfNotNull(
                "${time.format(Instant.ofEpochMilli(note.atMillis))} · ${note.kind}",
                note.description?.takeIf { it.isNotBlank() }?.let(::clean),
                note.trace?.takeIf { it.isNotBlank() }?.let { clean(shorten(it)) },
            ).joinToString("\n")
        }
    }

    /** One note per end: the [system]'s record, with the exception the app [wrote] down for it. */
    fun joined(system: List<CrashNote>, wrote: List<CrashNote>): List<CrashNote> {
        val left = wrote.toMutableList()
        val ends = system.map { end ->
            val own = left.filter { kotlin.math.abs(it.atMillis - end.atMillis) <= SAME_END_MS }
                .minByOrNull { kotlin.math.abs(it.atMillis - end.atMillis) } ?: return@map end
            left.remove(own)
            end.copy(trace = own.trace)
        }
        return ends + left
    }

    /** The first frames of an exception and of each of its causes. */
    fun shorten(trace: String): String {
        var frames = 0
        return trace.lineSequence().filter { line ->
            if (line.trimStart().startsWith("at ")) ++frames <= FRAMES else true.also { frames = 0 }
        }.joinToString("\n").take(MAX_TRACE)
    }

    /** Without what follows a link's question mark, or anything that looks like a key. Code lines stay as they are. */
    fun clean(text: String): String = text.lineSequence().joinToString("\n") { line ->
        if (line.trimStart().startsWith("at ") || NATIVE.matches(line)) {
            line
        } else {
            line.replace(QUERY, "$1?…").replace(NAMED_SECRET, "$1 …").replace(LONG_CODE, "…")
        }
    }

    /**
     * The names of code in the system's record of a native crash. The record also holds pieces of the app's
     * memory, which can be anything, so only what reads as a library, a function or a signal is taken.
     */
    fun nativeNames(record: ByteArray): String =
        NATIVE.findAll(String(record, Charsets.ISO_8859_1)).map { it.value }.distinct().take(60).joinToString("\n")

    /** The main thread's part of the system's record of a freeze. */
    fun mainThread(record: String): String {
        val from = record.indexOf("\"main\"")
        if (from < 0) return ""
        val end = record.indexOf("\n\n", from)
        return if (end < 0) record.substring(from) else record.substring(from, end)
    }

    private val TIME = DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm:ss", Locale.US)
    private val QUERY = Regex("(\\bhttps?://[^\\s?\"']+)\\?[^\\s\"']+")
    private val NAMED_SECRET = Regex("(?i)\\b((?:access_|enc|request_|api_)?(?:token|key|secret|password|authorization|cookie|bearer))\\b\\s*[:=]?\\s*(?=\\S*\\d)[^\\s,;\"')]{6,}")
    private val LONG_CODE = Regex("(?=[A-Za-z_\\-+/=]*\\d)(?=[\\d_\\-+/=]*[A-Za-z])[A-Za-z0-9_\\-+=]{20,}")
    private val NATIVE = Regex("\\b(?:SIG[A-Z]{3,5}|SEGV_[A-Z]+|_Z[A-Za-z0-9_]{4,120}|lib[A-Za-z0-9_+.\\-]{2,60}\\.so)\\b")
}
