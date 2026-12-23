package com.abhinavxt.newsforge.widget

import android.content.Context
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.action.actionStartActivity
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.abhinavxt.newsforge.MainActivity
import com.abhinavxt.newsforge.NewsForgeApp
import com.abhinavxt.newsforge.core.rank.MarketSchedule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the widget shows, kept so a failed fetch still has something to draw. */
data class WidgetSnapshot(
    val indices: List<Triple<String, Double, Double?>> = emptyList(),
    val advances: Int? = null,
    val declines: Int? = null,
    /** Followed names with the biggest moves today, either way. */
    val movers: List<Pair<String, Double>> = emptyList(),
    val headline: String? = null,
    /** The strongest followed names from the last after-close sweep: symbol and score. */
    val strongest: List<Pair<String, Int>> = emptyList(),
    val atMillis: Long = 0L,
) {
    fun encode(): String = buildList {
        add("t|$atMillis")
        this@WidgetSnapshot.indices.forEach { (n, l, c) -> add("i|${clean(n)}|$l|${c ?: ""}") }
        if (advances != null && declines != null) add("b|$advances|$declines")
        this@WidgetSnapshot.movers.forEach { (s, c) -> add("m|${clean(s)}|$c") }
        headline?.let { add("h|${clean(it)}") }
        this@WidgetSnapshot.strongest.forEach { (sym, score) -> add("s|${clean(sym)}|$score") }
    }.joinToString("\n")

    companion object {
        private fun clean(s: String) = s.replace('|', '/').replace('\n', ' ')

        fun decode(raw: String?): WidgetSnapshot {
            var snap = WidgetSnapshot()
            for (line in raw.orEmpty().lineSequence()) {
                val f = line.split('|')
                snap = when (f.firstOrNull()) {
                    "t" -> snap.copy(atMillis = f.getOrNull(1)?.toLongOrNull() ?: 0L)
                    "i" -> f.getOrNull(2)?.toDoubleOrNull()?.let { l ->
                        snap.copy(indices = snap.indices + Triple(f[1], l, f.getOrNull(3)?.toDoubleOrNull()))
                    } ?: snap
                    "b" -> snap.copy(advances = f.getOrNull(1)?.toIntOrNull(), declines = f.getOrNull(2)?.toIntOrNull())
                    "m" -> f.getOrNull(2)?.toDoubleOrNull()?.let { snap.copy(movers = snap.movers + (f[1] to it)) } ?: snap
                    "h" -> snap.copy(headline = f.getOrNull(1))
                    "s" -> f.getOrNull(2)?.toIntOrNull()?.let { snap.copy(strongest = snap.strongest + (f[1] to it)) } ?: snap
                    else -> snap
                }
            }
            return snap
        }
    }
}

/**
 * A home-screen glance at the market: Nifty and Bank Nifty, breadth, the followed names
 * moving most, and the top story. Tapping it opens the app.
 *
 * Refreshed by the background sync every fifteen minutes and by the system's own
 * half-hourly update; each refresh fetches, and falls back to the last snapshot it saved.
 */
class MarketWidget : GlanceAppWidget() {

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val snapshot = load(context)
        provideContent { Content(snapshot) }
    }

    private suspend fun load(context: Context): WidgetSnapshot {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val held = WidgetSnapshot.decode(prefs.getString(KEY, null))
        // Outside the session the numbers do not move; the saved ones are the close.
        val stale = System.currentTimeMillis() - held.atMillis > FRESH_MS
        val live = MarketSchedule.isSessionActive(System.currentTimeMillis())
        if (!stale && !live) return held
        val fresh = try {
            withTimeoutOrNull(FETCH_TIMEOUT_MS) { fetch(context) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "widget fetch failed", e)
            null
        }
        if (fresh == null) return held
        prefs.edit().putString(KEY, fresh.encode()).apply()
        return fresh
    }

    private suspend fun fetch(context: Context): WidgetSnapshot = coroutineScope {
        val container = (context.applicationContext as NewsForgeApp).container
        val market = container.marketDataRepository
        val pulse = async { market.refreshPulse(); market.pulse().value }
        val followed = container.repository.watchlist().first().map { it.uppercase(Locale.US) }.toSet()
        val movers = async {
            if (followed.isEmpty()) emptyList()
            else market.indexRows("NIFTY 500").orEmpty()
                .mapNotNull { row ->
                    val s = row["symbol"]?.trim()?.uppercase(Locale.US) ?: return@mapNotNull null
                    if (s !in followed) return@mapNotNull null
                    row["pChange"]?.toDoubleOrNull()?.let { s to it }
                }
                .sortedByDescending { kotlin.math.abs(it.second) }
                .take(MOVERS)
        }
        val headline = async { container.repository.stories().first().firstOrNull()?.article?.title }
        val strongest = runCatching {
            container.strengthRepository.latest()
                .filter { it.verdict == com.abhinavxt.newsforge.core.research.Verdict.STRONG || it.verdict == com.abhinavxt.newsforge.core.research.Verdict.FAVOURABLE }
                .take(STRONGEST)
                .map { it.symbol to it.score }
        }.getOrDefault(emptyList())
        val p = pulse.await()
        WidgetSnapshot(
            indices = p?.indices.orEmpty()
                .filter { it.name in INDICES }
                .sortedBy { INDICES.indexOf(it.name) }
                .map { Triple(it.name, it.last, it.changePercent) },
            advances = p?.stats?.advances,
            declines = p?.stats?.declines,
            movers = movers.await(),
            headline = headline.await(),
            strongest = strongest,
            atMillis = System.currentTimeMillis(),
        )
    }

    @Composable
    private fun Content(s: WidgetSnapshot) {
        val ink = ColorProvider(Color(0xFFE6EDF3))
        val dim = ColorProvider(Color(0xFF8B949E))
        Column(
            GlanceModifier
                .fillMaxSize()
                .background(Color(0xFF0D1117))
                .cornerRadius(16.dp)
                .padding(12.dp)
                .clickable(actionStartActivity<MainActivity>()),
        ) {
            Row(GlanceModifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("NewsForge", style = TextStyle(color = ink, fontSize = 13.sp, fontWeight = FontWeight.Bold), modifier = GlanceModifier.defaultWeight())
                Text(
                    if (s.atMillis > 0) TIME.format(Instant.ofEpochMilli(s.atMillis)) else "—",
                    style = TextStyle(color = dim, fontSize = 11.sp),
                )
            }
            Spacer(GlanceModifier.height(6.dp))
            if (s.indices.isEmpty()) {
                Text("Waiting for the first update…", style = TextStyle(color = dim, fontSize = 12.sp))
            }
            s.indices.forEach { (name, last, change) -> MoveRow(name.removePrefix("NIFTY ").let { if (it == "50") "NIFTY 50" else it }, "%,.2f".format(Locale.US, last), change, ink, dim) }
            if (s.advances != null && s.declines != null) {
                Text(
                    "Breadth ${s.advances} up · ${s.declines} down",
                    style = TextStyle(color = dim, fontSize = 11.sp),
                    modifier = GlanceModifier.padding(top = 2.dp),
                )
            }
            if (s.movers.isNotEmpty()) {
                Spacer(GlanceModifier.height(6.dp))
                Text("YOUR LIST", style = TextStyle(color = dim, fontSize = 10.sp, fontWeight = FontWeight.Bold))
                s.movers.forEach { (symbol, change) -> MoveRow(symbol, "", change, ink, dim) }
            }
            if (s.strongest.isNotEmpty()) {
                Spacer(GlanceModifier.height(6.dp))
                Text("BUY STRENGTH", style = TextStyle(color = dim, fontSize = 10.sp, fontWeight = FontWeight.Bold))
                s.strongest.forEach { (symbol, score) ->
                    Row(GlanceModifier.fillMaxWidth().padding(vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(symbol, style = TextStyle(color = ink, fontSize = 12.sp, fontWeight = FontWeight.Medium), modifier = GlanceModifier.defaultWeight())
                        Text(
                            "$score " + if (score >= 70) "Strong" else "Favourable",
                            style = TextStyle(color = ColorProvider(Color(0xFF3FB950)), fontSize = 12.sp, fontWeight = FontWeight.Bold),
                        )
                    }
                }
            }
            s.headline?.let {
                Spacer(GlanceModifier.height(6.dp))
                Text(it, style = TextStyle(color = ink, fontSize = 12.sp), maxLines = 2)
            }
        }
    }

    @Composable
    private fun MoveRow(label: String, value: String, change: Double?, ink: ColorProvider, dim: ColorProvider) {
        Row(GlanceModifier.fillMaxWidth().padding(vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = TextStyle(color = ink, fontSize = 12.sp, fontWeight = FontWeight.Medium), modifier = GlanceModifier.defaultWeight())
            if (value.isNotEmpty()) Text("$value  ", style = TextStyle(color = dim, fontSize = 12.sp))
            change?.let {
                Text(
                    (if (it > 0) "▲ " else if (it < 0) "▼ " else "") + "%.2f%%".format(Locale.US, kotlin.math.abs(it)),
                    style = TextStyle(
                        color = ColorProvider(if (it > 0) Color(0xFF3FB950) else if (it < 0) Color(0xFFE5534B) else Color(0xFF8B949E)),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
            }
        }
    }

    companion object {
        private const val TAG = "MarketWidget"
        private const val PREFS = "market_widget"
        private const val KEY = "snapshot"
        private const val FRESH_MS = 10L * 60 * 1000
        private const val FETCH_TIMEOUT_MS = 25_000L
        private const val MOVERS = 3
        private const val STRONGEST = 3
        private val INDICES = listOf("NIFTY 50", "NIFTY BANK")
        private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM HH:mm", Locale.US).withZone(ZoneId.of("Asia/Kolkata"))

        /** Redraws every placed widget; a no-op when none is on the home screen. */
        suspend fun refreshAll(context: Context) {
            MarketWidget().updateAll(context)
        }
    }
}

class MarketWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = MarketWidget()
}
