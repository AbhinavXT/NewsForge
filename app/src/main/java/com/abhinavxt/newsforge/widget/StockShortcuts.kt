package com.abhinavxt.newsforge.widget

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.abhinavxt.newsforge.MainActivity
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.home.HomeLayout
import com.abhinavxt.newsforge.core.home.LauncherShortcuts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** The pinned stocks on a long press of the launcher icon. */
object StockShortcuts {

    /** Publishes the stocks pinned in [layouts], again whenever they change. Never returns. */
    suspend fun keepInStep(context: Context, layouts: Flow<HomeLayout>) {
        layouts
            .map { LauncherShortcuts.stocks(it.pins, ShortcutManagerCompat.getMaxShortcutCountPerActivity(context)) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)
            .collect { symbols ->
                // A shortcut list is a convenience: a launcher that refuses it must not stop the app.
                runCatching { withContext(Dispatchers.IO) { publish(context, symbols) } }
                    .onFailure { android.util.Log.w("StockShortcuts", it.javaClass.simpleName) }
            }
    }

    private fun publish(context: Context, symbols: List<String>) {
        ShortcutManagerCompat.setDynamicShortcuts(
            context,
            symbols.mapIndexed { rank, symbol ->
                ShortcutInfoCompat.Builder(context, "stock:$symbol")
                    .setShortLabel(symbol)
                    .setIcon(IconCompat.createWithResource(context, R.drawable.shortcut_stock))
                    .setRank(rank)
                    .setIntent(
                        Intent(context, MainActivity::class.java)
                            .setAction(Intent.ACTION_VIEW)
                            .putExtra(MainActivity.EXTRA_SYMBOL, symbol),
                    )
                    .build()
            },
        )
    }
}
