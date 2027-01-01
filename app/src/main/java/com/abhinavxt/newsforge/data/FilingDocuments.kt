package com.abhinavxt.newsforge.data

import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The words in filings' PDFs, read with the phone's own PDF reader and kept: a filing never changes.
 *
 * shortcut: needs Android 15, or 12 and up with a current system update; older phones do without
 * the detail. A PDF library would cover them if that turns out to matter.
 */
class FilingDocuments(private val extras: MarketExtrasRepository, private val cacheDir: File) {

    val supported: Boolean
        get() = Build.VERSION.SDK_INT >= 35 || (Build.VERSION.SDK_INT >= 31 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13)

    /** Text by link for as many of [links] as are held or can be fetched, at most [MAX_NEW] of them new. */
    suspend fun texts(links: List<String>): Map<String, String> = withContext(Dispatchers.IO) {
        if (!supported) return@withContext emptyMap()
        val held = links.filter { file(it).exists() }.associateWith { file(it).readText() }
        val gate = Semaphore(PARALLEL)
        val fresh = coroutineScope {
            links.filter { it !in held }.take(MAX_NEW).map { link ->
                async { gate.withPermit { read(link, file(link), MAX_PAGES)?.let { link to it } } }
            }.awaitAll().filterNotNull()
        }
        held + fresh
    }

    /** One filing in full, for a call transcript; [texts] reads only the first pages. */
    suspend fun whole(link: String): String? = withContext(Dispatchers.IO) {
        val kept = file(link, "-whole")
        if (kept.exists()) kept.readText() else if (supported) read(link, kept, WHOLE_PAGES) else null
    }

    /** The words of a PDF already on the phone, its first [WHOLE_PAGES] pages; empty where they cannot be read. */
    suspend fun textIn(pdf: File): String = withContext(Dispatchers.IO) {
        if (!supported) return@withContext ""
        try {
            ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { textOf(it, WHOLE_PAGES) }
        } catch (e: Exception) {
            Log.w("FilingDocuments", "unreadable: ${pdf.name}", e)
            ""
        }
    }

    private suspend fun read(link: String, keep: File, maxPages: Int): String? {
        val bytes = extras.document(link) ?: return null
        val pdf = File.createTempFile("filing", ".pdf", cacheDir)
        return try {
            pdf.writeBytes(bytes)
            val text = ParcelFileDescriptor.open(pdf, ParcelFileDescriptor.MODE_READ_ONLY).use { textOf(it, maxPages) }
            keep.apply { parentFile?.mkdirs() }.writeText(text)
            text
        } catch (e: Exception) {
            Log.w("FilingDocuments", "unreadable: $link", e)
            null
        } finally {
            pdf.delete()
        }
    }

    private fun textOf(fd: ParcelFileDescriptor, maxPages: Int): String = buildString {
        if (Build.VERSION.SDK_INT >= 35) {
            PdfRenderer(fd).use { pdf ->
                for (i in 0 until minOf(pdf.pageCount, maxPages)) pdf.openPage(i).use { page -> page.textContents.forEach { append(it.text).append('\n') } }
            }
        } else if (Build.VERSION.SDK_INT >= 31 && SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= 13) {
            PdfRendererPreV(fd).use { pdf ->
                for (i in 0 until minOf(pdf.pageCount, maxPages)) pdf.openPage(i).use { page -> page.textContents.forEach { append(it.text).append('\n') } }
            }
        }
    }

    private fun file(link: String, suffix: String = "") = File(File(cacheDir, "filings"), link.substringAfterLast('/').replace(Regex("[^\\w.-]"), "_") + suffix + ".txt")

    companion object {
        /** About a megabyte each, so a first visit costs some fifteen; the next visit reads the next ones. */
        private const val MAX_NEW = 12
        private const val MAX_PAGES = 6
        /** Past any earnings call; a guard against a filing that is really an annual report. */
        const val WHOLE_PAGES = 80
        private const val PARALLEL = 3
    }
}
