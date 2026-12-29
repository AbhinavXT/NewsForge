package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.tag.SymbolRenames
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import android.content.Context
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.appearance.TextSize
import com.abhinavxt.newsforge.core.news.NewsFilter
import com.abhinavxt.newsforge.core.research.ResearchHome
import com.abhinavxt.newsforge.ui.theme.AppTheme
import com.abhinavxt.newsforge.ui.theme.ThemeMode

/**
 * Which theme the reader picked, and whether it is light, dark or follows the phone.
 *
 * Stored by enum name, so reordering or adding themes never moves anyone onto a different
 * one, and a name a later build no longer has falls back to the default.
 */
class AppearancePreferences(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(context.applicationContext.getSharedPreferences("appearance", Context.MODE_PRIVATE))

    var theme: AppTheme
        get() = AppTheme.parse(prefs.getString(KEY_THEME, null))
        set(value) = prefs.edit().putString(KEY_THEME, value.name).apply()

    var mode: ThemeMode
        get() = ThemeMode.parse(prefs.getString(KEY_MODE, null))
        set(value) = prefs.edit().putString(KEY_MODE, value.name).apply()

    var textSize: TextSize
        get() = TextSize.parse(prefs.getString(KEY_TEXT_SIZE, null))
        set(value) = prefs.edit().putString(KEY_TEXT_SIZE, value.name).apply()

    /** Names of the tools last opened from the Tools screen, newest first. */
    var recentTools: List<String>
        get() = prefs.getString(KEY_RECENT_TOOLS, null)?.split(',').orEmpty()
        set(value) = prefs.edit().putString(KEY_RECENT_TOOLS, value.joinToString(",")).apply()

    private val recentState = MutableStateFlow(SymbolRenames.current(prefs.getString(KEY_RECENT_STOCKS, null)?.split(',').orEmpty()))
    /** Symbols of the stock pages last opened, newest first. Not part of the backup file. */
    val recentStocks: StateFlow<List<String>> = recentState.asStateFlow()

    fun stockOpened(symbol: String) = setRecentStocks(ResearchHome.opened(recentState.value, symbol))

    /** @return what was there, for Undo. */
    fun clearRecentStocks(): List<String> = recentState.value.also { setRecentStocks(emptyList()) }

    fun restoreRecentStocks(cleared: List<String>) = setRecentStocks(ResearchHome.restored(recentState.value, cleared))

    private fun setRecentStocks(next: List<String>) {
        prefs.edit().putString(KEY_RECENT_STOCKS, next.joinToString(",").ifEmpty { null }).apply()
        recentState.value = next
    }

    private val newsFilterState = MutableStateFlow(NewsFilter.of(prefs.getString(KEY_NEWS_FILTER, null)))
    /** The chip chosen above a stock's news, for every stock. */
    val stockNewsFilter: StateFlow<NewsFilter> = newsFilterState.asStateFlow()

    fun setStockNewsFilter(filter: NewsFilter) {
        prefs.edit().putString(KEY_NEWS_FILTER, filter.name).apply()
        newsFilterState.value = filter
    }

    private val swipeState = MutableStateFlow(prefs.getBoolean(KEY_SWIPE, true))
    /** Whether a stock's tabs also change with a swipe left or right. */
    val swipeStockTabs: StateFlow<Boolean> = swipeState.asStateFlow()

    fun setSwipeStockTabs(on: Boolean) {
        prefs.edit().putBoolean(KEY_SWIPE, on).apply()
        swipeState.value = on
    }

    private companion object {
        const val KEY_NEWS_FILTER = "stock_news_filter"
        const val KEY_SWIPE = "swipe_stock_tabs"
        const val KEY_THEME = "theme"
        const val KEY_MODE = "mode"
        const val KEY_TEXT_SIZE = "text_size"
        const val KEY_RECENT_TOOLS = "recent_tools"
        const val KEY_RECENT_STOCKS = "recent_stocks"
    }
}
