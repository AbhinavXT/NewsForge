package com.abhinavxt.newsforge.ui.home

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.NewsForgeApp
import com.abhinavxt.newsforge.core.home.HomePin
import com.abhinavxt.newsforge.core.home.HomePins
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.firstOrNull

/** "Pin to Home" or "Unpin from Home", with what it does. */
class PinAction(val label: String, val toggle: () -> Unit)

/** For [pin] on a screen other than Home; null when there is nothing to pin or the layout is not read yet. */
@Composable
fun pinAction(pin: HomePin?): PinAction? {
    val context = LocalContext.current.applicationContext
    val preferences = (context as NewsForgeApp).container.homePreferences
    val layout by preferences.current.collectAsStateWithLifecycle()
    // Collecting is what reads the layout, if Home has not been shown.
    LaunchedEffect(preferences) { preferences.layout.catch { }.firstOrNull() }
    val pins = layout?.pins ?: return null
    if (pin == null) return null
    val pinned = pins.any { it.key == pin.key }
    return PinAction(if (pinned) "Unpin from Home" else "Pin to Home") {
        // Asked of the layout as it is now, which a quick second tap has already changed.
        val now = preferences.current.value?.pins.orEmpty()
        val refusal = if (pinned) null else HomePins.refusal(now, pin)
        preferences.update { it.copy(pins = if (pinned) HomePins.unpin(it.pins, pin.key) else HomePins.pin(it.pins, pin)) }
        Toast.makeText(context, refusal ?: if (pinned) "Removed from Home" else "Pinned to Home", Toast.LENGTH_SHORT).show()
    }
}
