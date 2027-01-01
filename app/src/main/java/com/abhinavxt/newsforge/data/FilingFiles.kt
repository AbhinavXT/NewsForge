package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.feed.NseSession
import com.abhinavxt.newsforge.core.filing.FilingCache
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.net.FetchResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest

/** The PDFs opened lately, kept whole in [folder], which the system may empty when it is short of room. */
class FilingFiles(private val extras: MarketExtrasRepository, private val folder: File) {

    sealed interface Got {
        data class Ready(val file: File) : Got
        data class Failed(val message: String) : Got
    }

    /** The PDF at [url]: the copy held, which needs no network, or a fresh download. */
    suspend fun get(url: String): Got = withContext(Dispatchers.IO) {
        val kept = file(url)
        if (kept.isFile) {
            kept.setLastModified(System.currentTimeMillis())
            return@withContext Got.Ready(kept)
        }
        folder.mkdirs()
        // Written beside and renamed once whole, so half a file is never taken for the filing.
        val part = File.createTempFile("download", PART, folder)
        try {
            val answer = extras.documentTo(url, part, MOST_BYTES)
            when {
                answer is FetchResult.Failure -> Got.Failed(
                    when {
                        answer.message == FeedFetcher.TOO_LARGE -> "This file is too large to show here."
                        answer.status == NseSession.REJECTED_STATUS -> "The site sent a page, not a PDF."
                        answer.status > 0 -> "The site answered ${answer.status}."
                        else -> "Couldn't reach the site. Check the connection."
                    },
                )
                !isPdf(part) -> Got.Failed("The site sent a page, not a PDF.")
                !part.renameTo(kept) -> Got.Failed("The file could not be saved.")
                else -> {
                    trim()
                    Got.Ready(kept)
                }
            }
        } finally {
            part.delete()
        }
    }

    /** Lets a file that will not open be fetched again. */
    fun drop(url: String) {
        file(url).delete()
    }

    private fun trim() {
        val files = folder.listFiles().orEmpty()
        // Left by an app that was stopped mid-download.
        val stale = System.currentTimeMillis() - STALE_MS
        files.filter { it.name.endsWith(PART) && it.lastModified() < stale }.forEach { it.delete() }
        val kept = files.filter { it.name.endsWith(".pdf") }.map { FilingCache.Entry(it.name, it.length(), it.lastModified()) }
        FilingCache.excess(kept).forEach { File(folder, it).delete() }
    }

    private fun file(url: String) = File(
        folder,
        MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) } + ".pdf",
    )

    private fun isPdf(file: File): Boolean {
        val head = ByteArray(1024)
        val read = file.inputStream().use { it.read(head) }
        return read > 0 && "%PDF" in String(head, 0, read, Charsets.ISO_8859_1)
    }

    private companion object {
        const val PART = ".part"
        const val MOST_BYTES = 50L * 1024 * 1024
        const val STALE_MS = 60L * 60 * 1000
    }
}
