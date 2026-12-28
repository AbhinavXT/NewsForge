package com.abhinavxt.newsforge.widget

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.abhinavxt.newsforge.MainActivity
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.home.HomeLayout
import com.abhinavxt.newsforge.core.home.LauncherShortcut
import com.abhinavxt.newsforge.core.home.LauncherShortcuts
import com.abhinavxt.newsforge.core.home.PinScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * The long press on the launcher icon: pinned stocks and screens. All are dynamic, as Android
 * clears the running app to open a shortcut declared in XML.
 */
object ShortcutPublisher {

    /** Publishes for the pins in [layouts], again whenever they change. Never returns. */
    suspend fun keepInStep(context: Context, layouts: Flow<HomeLayout>) {
        layouts
            .map { LauncherShortcuts.select(it.pins, ShortcutManagerCompat.getMaxShortcutCountPerActivity(context)) }
            .distinctUntilChanged()
            .flowOn(Dispatchers.IO)
            .collect { wanted ->
                // A shortcut list is a convenience: a launcher that refuses it must not stop the app.
                runCatching { withContext(Dispatchers.IO) { publish(context, wanted) } }
                    .onFailure { android.util.Log.w("ShortcutPublisher", it.javaClass.simpleName) }
            }
    }

    private fun publish(context: Context, wanted: List<LauncherShortcut>) {
        ShortcutManagerCompat.setDynamicShortcuts(context, wanted.mapIndexed { rank, it -> info(context, it, rank) })
    }

    private fun info(context: Context, shortcut: LauncherShortcut, rank: Int): ShortcutInfoCompat {
        // The flags of a tapped notification: the running activity is handed the intent, not replaced.
        val intent = Intent(context, MainActivity::class.java)
            .setAction(Intent.ACTION_VIEW)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val (label, icon) = when (shortcut) {
            is LauncherShortcut.Stock -> {
                intent.putExtra(MainActivity.EXTRA_SYMBOL, shortcut.symbol)
                shortcut.symbol to R.drawable.shortcut_stock
            }
            is LauncherShortcut.Screen -> {
                intent.putExtra(MainActivity.EXTRA_OPEN_SCREEN, shortcut.screen.id)
                shortcut.screen.label to icon(shortcut.screen)
            }
        }
        return ShortcutInfoCompat.Builder(context, shortcut.id)
            .setShortLabel(label)
            .setIcon(IconCompat.createWithResource(context, icon))
            .setRank(rank)
            .setIntent(intent)
            .build()
    }

    private fun icon(screen: PinScreen): Int = when (screen) {
        PinScreen.SCANS -> R.drawable.shortcut_scans
        PinScreen.IPOS -> R.drawable.shortcut_ipos
        PinScreen.ASK -> R.drawable.shortcut_ask
        PinScreen.PAPER -> R.drawable.shortcut_paper
        else -> R.drawable.shortcut_stock
    }
}
