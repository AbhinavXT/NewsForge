package com.abhinavxt.newsforge.ui.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.browser.customtabs.CustomTabsIntent
import com.abhinavxt.newsforge.core.filing.FilingLinks
import com.abhinavxt.newsforge.core.filing.LinkKind

/** Opens article links. */
object Links {

    /**
     * Custom Tabs rather than an in-app WebView.
     *
     * Publisher sites are heavy and paywalled; a WebView would mean owning cookies,
     * consent dialogs and login state for a dozen news sites. Custom Tabs hands all of
     * that to the user's browser, where they are already signed in, and comes back in one
     * gesture. Falls back to a plain view intent when no browser supports it.
     */
    fun open(context: Context, url: String) {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return
        try {
            CustomTabsIntent.Builder()
                .setShowTitle(true)
                .build()
                .launchUrl(context, uri)
        } catch (e: ActivityNotFoundException) {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri))
            } catch (inner: ActivityNotFoundException) {
                Log.w(TAG, "No app can open $url", inner)
            }
        }
    }

    /**
     * Whether [url] names a file rather than a page — a PDF, a slide deck, a filing.
     *
     * The reader extracts HTML and has nothing to show for these. Judged by extension, which is free; links
     * that hide their type behind a script URL are caught later by the reader's content-type check.
     */
    fun isFile(url: String): Boolean = FilingLinks.kind(url) != LinkKind.PAGE

    private const val TAG = "Links"
}
