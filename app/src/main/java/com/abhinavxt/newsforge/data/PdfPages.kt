package com.abhinavxt.newsforge.data

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.Log
import com.abhinavxt.newsforge.core.filing.PageSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/**
 * One open PDF, drawn a page at a time with the phone's own reader, which is not safe across threads and holds one
 * page open at once: everything after [open] takes the lock.
 */
class PdfPages private constructor(
    private val descriptor: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    /** Each page's width and height as it states them. */
    val sizes: List<Pair<Int, Int>>,
) {
    private val lock = Mutex()
    private var closed = false

    /** Page [index] on white, for showing [width] pixels wide; null once closed, or if it will not draw. */
    suspend fun render(index: Int, width: Int): Bitmap? = withContext(Dispatchers.IO) {
        lock.withLock {
            if (closed) return@withLock null
            try {
                renderer.openPage(index).use { page ->
                    val (w, h) = PageSize.bitmap(page.width, page.height, width)
                    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(Color.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bitmap
                }
            } catch (e: Exception) {
                Log.w(TAG, "page $index will not draw", e)
                null
            } catch (e: OutOfMemoryError) {
                Log.w(TAG, "page $index is too much to draw", e)
                null
            }
        }
    }

    /** Waits, on [scope], for a page being drawn. */
    fun close(scope: CoroutineScope) {
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                if (closed) return@withLock
                closed = true
                renderer.close()
                descriptor.close()
            }
        }
    }

    companion object {
        private const val TAG = "PdfPages"

        /**
         * @throws SecurityException for a file locked with a password.
         * @throws java.io.IOException for one that is not a readable PDF.
         */
        fun open(file: File): PdfPages {
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            var renderer: PdfRenderer? = null
            try {
                val opened = PdfRenderer(descriptor).also { renderer = it }
                val sizes = (0 until opened.pageCount).map { i -> opened.openPage(i).use { it.width to it.height } }
                return PdfPages(descriptor, opened, sizes)
            } catch (e: Exception) {
                renderer?.close()
                descriptor.close()
                throw e
            }
        }
    }
}
