package com.abhinavxt.newsforge.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import android.content.Context
import com.abhinavxt.newsforge.ui.theme.AppTheme
import com.abhinavxt.newsforge.ui.theme.ThemeMode

/**
 * Which theme the reader picked, and whether it is light, dark or follows the phone.
 *
 * Stored by enum name, so reordering or adding themes never moves anyone onto a different
 * one, and a name a later build no longer has falls back to the default.
 */
class AppearancePreferences(context: Context) {

    private val prefs =
        context.applicationContext.getSharedPreferences("appearance", Context.MODE_PRIVATE)

    var theme: AppTheme
        get() = AppTheme.parse(prefs.getString(KEY_THEME, null))
        set(value) = prefs.edit().putString(KEY_THEME, value.name).apply()

    var mode: ThemeMode
        get() = ThemeMode.parse(prefs.getString(KEY_MODE, null))
        set(value) = prefs.edit().putString(KEY_MODE, value.name).apply()

    /** Names of the tools last opened from the Tools screen, newest first. */
    var recentTools: List<String>
        get() = prefs.getString(KEY_RECENT_TOOLS, null)?.split(',').orEmpty()
        set(value) = prefs.edit().putString(KEY_RECENT_TOOLS, value.joinToString(",")).apply()

    private val swipeState = MutableStateFlow(prefs.getBoolean(KEY_SWIPE, true))
    /** Whether a stock's tabs also change with a swipe left or right. */
    val swipeStockTabs: StateFlow<Boolean> = swipeState.asStateFlow()

    fun setSwipeStockTabs(on: Boolean) {
        prefs.edit().putBoolean(KEY_SWIPE, on).apply()
        swipeState.value = on
    }

    private companion object {
        const val KEY_SWIPE = "swipe_stock_tabs"
        const val KEY_THEME = "theme"
        const val KEY_MODE = "mode"
        const val KEY_RECENT_TOOLS = "recent_tools"
    }
}
