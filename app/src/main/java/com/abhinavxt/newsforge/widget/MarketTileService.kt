package com.abhinavxt.newsforge.widget

import android.app.PendingIntent
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import com.abhinavxt.newsforge.MainActivity
import com.abhinavxt.newsforge.NewsForgeApp
import com.abhinavxt.newsforge.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale

/**
 * A Quick Settings tile: the Nifty and the day's breadth one swipe down from anywhere.
 * Refreshes each time the shade opens (cheaply: the pulse is rate-limited upstream);
 * tapping it opens the app.
 */
class MarketTileService : TileService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        job?.cancel()
        job = scope.launch {
            val container = (applicationContext as NewsForgeApp).container
            val pulse = runCatching {
                withTimeoutOrNull(8_000) {
                    container.marketDataRepository.refreshPulse()
                    container.marketDataRepository.pulse().value
                }
            }.onFailure { Log.w(TAG, "tile refresh failed", it) }.getOrNull() ?: container.marketDataRepository.pulse().value
            val tile = qsTile ?: return@launch
            val nifty = pulse?.indices?.firstOrNull { it.name == "NIFTY 50" }
            if (nifty == null) {
                tile.label = "Nifty"
                tile.subtitle = "No data yet"
                tile.state = Tile.STATE_INACTIVE
            } else {
                tile.label = String.format(Locale.US, "Nifty %,.0f", nifty.last)
                val breadth = pulse.stats?.let { s -> if (s.advances != null && s.declines != null) " · ${s.advances}↑ ${s.declines}↓" else "" }.orEmpty()
                val change = nifty.changePercent
                tile.subtitle = (change?.let { String.format(Locale.US, "%+.2f%%", it) } ?: "—") + breadth
                tile.state = if ((change ?: 0.0) >= 0) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
            }
            tile.icon = Icon.createWithResource(this@MarketTileService, R.drawable.ic_chart)
            tile.updateTile()
        }
    }

    override fun onStopListening() {
        job?.cancel()
        super.onStopListening()
    }

    // Lint misses that the old call only runs below Android 14.
    @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        val intent = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(intent)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "MarketTile"
    }
}
