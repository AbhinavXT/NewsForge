package com.abhinavxt.newsforge.core.filing

import kotlin.math.sqrt

/** The size a PDF page is laid out and drawn at, whatever size it says it is. */
object PageSize {
    /** About 16 MB a bitmap: a few pages are held at once, on phones with 4 GB. */
    const val MOST_PIXELS = 4_000_000L
    private const val MOST_SIDE = 4096

    /** Height over width, kept within what can be laid out. */
    fun aspect(width: Int, height: Int): Float =
        if (width <= 0 || height <= 0) 1.414f else (height.toFloat() / width).coerceIn(0.05f, 20f)

    /** Pixels of the bitmap for a page shown [shownWidth] wide: the same shape, never more than the limits. */
    fun bitmap(width: Int, height: Int, shownWidth: Int): Pair<Int, Int> {
        val aspect = aspect(width, height)
        var w = shownWidth.coerceAtLeast(1).toFloat()
        var h = w * aspect
        val shrink = minOf(1f, sqrt(MOST_PIXELS / (w * h)), MOST_SIDE / w, MOST_SIDE / h)
        w *= shrink
        h *= shrink
        return w.toInt().coerceAtLeast(1) to h.toInt().coerceAtLeast(1)
    }
}
