package com.abhinavxt.newsforge.ui.util

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.FileProvider
import java.io.File

object Share {

    /**
     * Opens the system share sheet.
     *
     * `createChooser` rather than the bare intent so the target is always chosen fresh —
     * a news link goes to a different place each time, and a remembered default here
     * would be wrong more often than right.
     */
    fun text(context: Context, body: String, subject: String? = null) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, body)
            subject?.let { putExtra(Intent.EXTRA_SUBJECT, it) }
        }
        try {
            context.startActivity(Intent.createChooser(intent, null))
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No app can handle a share", e)
        }
    }

    /** A downloaded PDF, under [name] rather than the cache's own name for it. */
    fun pdf(context: Context, file: File, name: String) {
        val title = name.replace(Regex("[^\\w .-]"), " ").trim().take(80).ifEmpty { "document" }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.filings", file, "$title.pdf")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newRawUri(title, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            context.startActivity(Intent.createChooser(intent, null))
        } catch (e: ActivityNotFoundException) {
            Log.w(TAG, "No app can take a PDF", e)
        }
    }

    private const val TAG = "Share"
}
