package com.abhinavxt.newsforge.data

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import com.abhinavxt.newsforge.core.crash.CrashNote
import com.abhinavxt.newsforge.core.crash.CrashReport
import java.io.File

/**
 * What is known of the times the app closed by itself: the exceptions it wrote down as it went, and the
 * system's own record, which also has ends no code of ours sees. Kept on the phone, out of the backup, and
 * sent nowhere: the reader copies it or does not.
 */
class CrashLog(private val context: Context) {

    // Not in the backup: it is about this phone.
    private val folder = File(context.noBackupFilesDir, "crash")
    private val seen = File(folder, "seen")

    /** Writes down any exception that ends the app, then lets it end as it would have. */
    fun install() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            // Nothing here may stop the app from ending.
            try {
                folder.mkdirs()
                File(folder, "${System.currentTimeMillis()}$SUFFIX").writeText("On ${thread.name}, ${version()}\n${error.stackTraceToString()}")
                written().drop(KEPT).forEach { it.delete() }
            } catch (_: Throwable) {
            }
            before?.uncaughtException(thread, error)
        }
    }

    /** What to show the reader, or null when the app has not closed by itself since they last looked. Not for the main thread. */
    fun unseen(now: Long = System.currentTimeMillis()): String? = runCatching {
        val since = maxOf(seen.takeIf { it.exists() }?.readText()?.toLongOrNull() ?: 0L, now - OLDEST_MS)
        val wrote = written().mapNotNull { file ->
            val at = file.name.removeSuffix(SUFFIX).toLongOrNull()?.takeIf { it > since } ?: return@mapNotNull null
            CrashNote(at, "Error in the app", trace = file.readText())
        }
        CrashReport.text(
            app = "NewsForge ${version()}",
            phone = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}",
            notes = CrashReport.joined(ends().filter { it.atMillis > since }, wrote),
        )
    }.getOrNull()

    fun markSeen() {
        runCatching {
            folder.mkdirs()
            seen.writeText(System.currentTimeMillis().toString())
        }
    }

    private fun written(): List<File> = folder.listFiles { f -> f.name.endsWith(SUFFIX) }.orEmpty().sortedByDescending { it.name }

    private fun version(): String = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    private fun ends(): List<CrashNote> {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return emptyList()
        return manager.getHistoricalProcessExitReasons(null, 0, 0).mapNotNull { end ->
            val kind = kindOf(end) ?: return@mapNotNull null
            val memory = if (end.pss > 0) ", using ${end.pss / 1024} MB" else ""
            CrashNote(end.timestamp, kind + memory, end.description, runCatching { traceOf(end) }.getOrNull())
        }
    }

    private fun kindOf(end: ApplicationExitInfo): String? = when (end.reason) {
        ApplicationExitInfo.REASON_CRASH -> "Error in the app"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "Error in native code"
        ApplicationExitInfo.REASON_ANR -> "Stopped responding"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "Could not start"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Closed for using too much"
        // The phone ends apps it is not showing all the time, which is no fault.
        ApplicationExitInfo.REASON_LOW_MEMORY -> "Closed for lack of memory".takeIf { end.shown }
        ApplicationExitInfo.REASON_SIGNALED -> "Closed by signal ${end.status}".takeIf { end.shown }
        ApplicationExitInfo.REASON_OTHER -> "Closed by the phone".takeIf { end.shown }
        else -> null
    }

    private val ApplicationExitInfo.shown: Boolean get() = importance <= RunningAppProcessInfo.IMPORTANCE_FOREGROUND

    private fun traceOf(end: ApplicationExitInfo): String? = when (end.reason) {
        ApplicationExitInfo.REASON_ANR -> end.traceInputStream?.use { CrashReport.mainThread(it.readBytes().decodeToString()) }
        ApplicationExitInfo.REASON_CRASH_NATIVE -> end.traceInputStream?.use { CrashReport.nativeNames(it.readBytes()) }
        else -> null
    }

    private companion object {
        const val SUFFIX = ".txt"
        const val KEPT = 5
        const val OLDEST_MS = 7L * 24 * 60 * 60 * 1000
    }
}
