package com.abhinavxt.newsforge.ui.util

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * Opens a link that is not an article: a PDF inside the app, anything else in the browser. Provided by the shell,
 * for screens too deep to hand it to.
 */
val LocalOpenFile = staticCompositionLocalOf<(url: String, title: String?, symbol: String?) -> Unit> {
    { _, _, _ -> error("No link opener") }
}
