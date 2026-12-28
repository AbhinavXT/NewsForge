package com.abhinavxt.newsforge.data

import android.util.Log
import com.abhinavxt.newsforge.core.notify.AlertLog
import com.abhinavxt.newsforge.core.notify.AlertType
import com.abhinavxt.newsforge.core.notify.LoggedAlert
import java.io.File
import java.io.IOException

/**
 * The notifications posted lately, kept in [file]. A failure to read or write it is never
 * passed on: the record must not stop an alert.
 */
class AlertLogRepository(
    private val file: File,
    private val clock: () -> Long = System::currentTimeMillis,
    private val warn: (String, IOException) -> Unit = { message, e -> Log.w("AlertLog", message, e) },
) {
    private var held: List<LoggedAlert>? = null

    /** Lines in the file, the damaged and the old with them. */
    private var lines = 0

    @Synchronized
    fun record(type: AlertType, symbols: List<String>, title: String) {
        val before = load()
        val entry = AlertLog.entry(clock(), type, symbols, title)
        val all = before + entry
        held = all
        try {
            file.parentFile?.mkdirs()
            // A leading newline closes any line the app was stopped in the middle of.
            file.appendText("\n" + AlertLog.encode(entry))
            lines++
            // Some slack, so a full log is not rewritten at every alert.
            if (lines > AlertLog.MAX_ENTRIES + SLACK) rewrite(AlertLog.prune(all, clock()))
        } catch (e: IOException) {
            warn("alert log not written", e)
        }
    }

    /** Oldest first; [from] and [to] are both included. */
    @Synchronized
    fun entries(from: Long, to: Long): List<LoggedAlert> = load().filter { it.at in from..to }

    private fun load(): List<LoggedAlert> {
        held?.let { return it }
        val read = try {
            if (file.exists()) file.readLines().filter { it.isNotBlank() } else emptyList()
        } catch (e: IOException) {
            // Not remembered, so the next call reads again and nothing is rewritten over it.
            warn("alert log not read", e)
            return emptyList()
        }
        lines = read.size
        val kept = AlertLog.prune(read.mapNotNull(AlertLog::decode), clock())
        held = kept
        if (kept.size < read.size) {
            try {
                rewrite(kept)
            } catch (e: IOException) {
                warn("alert log not trimmed", e)
            }
        }
        return kept
    }

    private fun rewrite(entries: List<LoggedAlert>) {
        val next = File(file.path + ".tmp")
        next.writeText(entries.joinToString("") { "\n" + AlertLog.encode(it) })
        if (!next.renameTo(file)) throw IOException("could not replace ${file.name}")
        held = entries
        lines = entries.size
    }

    private companion object {
        const val SLACK = 100
    }
}
