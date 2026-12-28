package com.abhinavxt.newsforge.widget

import android.content.Context
import android.content.Intent
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.abhinavxt.newsforge.MainActivity
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.home.HomeLayout
import com.abhinavxt.newsforge.core.home.HomePin
import com.abhinavxt.newsforge.core.home.LauncherShortcut
import com.abhinavxt.newsforge.core.home.LauncherShortcuts
import com.abhinavxt.newsforge.core.home.PinScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

/**
 * The long press on the launcher icon: pinned stocks and screens. All are dynamic, as Android
 * clears the running app to open a shortcut declared in XML.
 */
object ShortcutPublisher {

    private val foregrounds = MutableStateFlow(0)

    /** The app came to the front, where the system lifts its limit on how often shortcuts change. */
    fun foregrounded() = foregrounds.update { it + 1 }

    /** Publishes for the pins in [layouts], again whenever they change. Never returns. */
    suspend fun keepInStep(context: Context, layouts: Flow<HomeLayout>) {
        var published: List<LauncherShortcut>? = null
        layouts
            .combine(foregrounds) { layout, _ -> layout }
            .collect { layout ->
                // A shortcut list is a convenience: a launcher that refuses it must not stop the app.
                runCatching {
                    withContext(Dispatchers.IO) {
                        matchCopies(context, layout.pins)
                        val max = ShortcutManagerCompat.getMaxShortcutCountPerActivity(context)
                        val wanted = LauncherShortcuts.select(layout.pins, max)
                        // Left as it was when refused, so the next time to the front tries again.
                        if (wanted != published && publish(context, wanted)) published = wanted
                    }
                }.onFailure { android.util.Log.w("ShortcutPublisher", it.javaClass.simpleName) }
            }
    }

    // A copy dragged to the home screen outlives the list here, so it is switched off and on with the pin.
    private fun matchCopies(context: Context, pins: List<HomePin>) {
        val copies = ShortcutManagerCompat.getShortcuts(context, ShortcutManagerCompat.FLAG_MATCH_PINNED)
        val (gone, held) = copies.partition { LauncherShortcuts.unpinned(it.id, pins) }
        val off = gone.filter { it.isEnabled }.map { it.id }
        if (off.isNotEmpty()) ShortcutManagerCompat.disableShortcuts(context, off, "No longer pinned")
        val on = held.filter { !it.isEnabled }
        if (on.isNotEmpty()) ShortcutManagerCompat.enableShortcuts(context, on)
    }

    private fun publish(context: Context, wanted: List<LauncherShortcut>): Boolean =
        ShortcutManagerCompat.setDynamicShortcuts(context, wanted.mapIndexed { rank, it -> info(context, it, rank) })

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
