package com.abhinavxt.newsforge.ui.tickerforge

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.data.TickerForge
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.PrimaryButton
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.TonalButton
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.util.Links
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

private val PAGES = listOf(
    "Chart" to "/", "Desk" to "/desk", "Board" to "/board", "Portfolio" to "/portfolio", "Scanner" to "/scanner",
    "Query" to "/query", "Screen" to "/screen", "Backtest" to "/backtest", "Journal" to "/journal", "Paper" to "/paper",
    "Valuation" to "/valuation", "Fundamentals" to "/fundamentals", "Results" to "/results", "Actions" to "/actions",
    "Metrics" to "/metrics", "Settings" to "/settings",
)

/** TickerForge's own pages, served from inside the app. */
@Composable
fun TickerForgeScreen(tickerForge: TickerForge, onBack: () -> Unit) {
    val configured by tickerForge.configured.collectAsState()
    var setup by rememberSaveable { mutableStateOf(!configured) }
    var error by remember { mutableStateOf<String?>(null) }
    var running by remember { mutableStateOf(false) }
    var attempt by remember { mutableStateOf(0) }
    var path by rememberSaveable { mutableStateOf("/") }
    var web by remember { mutableStateOf<WebView?>(null) }

    LaunchedEffect(configured, setup, attempt) {
        if (setup) return@LaunchedEffect
        error = tickerForge.start()
        running = error == null
    }
    BackHandler(enabled = !setup && web?.canGoBack() == true) { web?.goBack() }
    BackHandler(enabled = setup && configured) { setup = false }

    Column(Modifier.fillMaxSize().imePadding()) {
        ScreenHeader(
            title = "TickerForge",
            subtitle = if (setup) "Kite keys and your data" else "Charts, backtests, journal and valuation, on this phone",
            onBack = onBack,
            actions = {
                if (!setup) {
                    IconCircleButton(R.drawable.ic_refresh, "Reload", onClick = { if (running) web?.reload() else attempt++ })
                    IconCircleButton(R.drawable.ic_settings, "Kite keys and data", onClick = { setup = true; running = false })
                }
            },
        )
        when {
            setup -> Setup(tickerForge, configured) { setup = false }
            error != null -> EmptyState(
                R.drawable.ic_chart, "TickerForge did not start", body = error.orEmpty(), actionLabel = "Try again", onAction = { attempt++ },
            )
            !running -> Column(Modifier.padding(ScreenGutter)) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Starting TickerForge…", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
            }
            else -> {
                ChipStrip {
                    if (configured && !tickerForge.loggedInToday) NfChip("Log in to Kite", selected = false, onClick = { web?.loadUrl(TickerForge.URL + "/login") })
                    PAGES.forEach { (label, to) -> NfChip(label, selected = path == to, onClick = { web?.loadUrl(TickerForge.URL + to) }) }
                }
                AndroidView(
                    factory = { context -> webView(context, tickerForge.key) { path = it }.also { it.loadUrl(TickerForge.URL + path); web = it } },
                    onRelease = { web = null; it.destroy() },
                    // Unclipped, the page paints over the header.
                    modifier = Modifier.fillMaxSize().clipToBounds(),
                )
            }
        }
    }
}

@SuppressLint("SetJavaScriptEnabled")
private fun webView(context: Context, key: String, onPath: (String) -> Unit): WebView {
    // Lax, not Strict: Kite's login comes back as a redirect from another site.
    CookieManager.getInstance().setCookie(TickerForge.URL, "${TickerForge.COOKIE}=$key; Path=/; HttpOnly; SameSite=Lax")
    return WebView(context).apply {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url
                if (isOurs(url) || url.scheme == "https" && url.host.orEmpty().let { it == "zerodha.com" || it.endsWith(".zerodha.com") || it == "kite.trade" || it.endsWith(".kite.trade") }) return false
                Links.open(context, url.toString())
                return true
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                Uri.parse(url).takeIf(::isOurs)?.let { onPath(it.path ?: "/") }
            }
        }
        setDownloadListener { url, _, disposition, type, _ ->
            if (isOurs(Uri.parse(url))) save(context, url, key, URLUtil.guessFileName(url, disposition, type), type)
        }
    }
}

private fun isOurs(url: Uri) = url.scheme == "http" && url.host == "127.0.0.1" && url.port == TickerForge.PORT

/** The system's downloader cannot carry the app's cookie, so exports are fetched here. */
private fun save(context: Context, url: String, key: String, name: String, type: String?) {
    val app = context.applicationContext
    kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch {
        val ok = withContext(Dispatchers.IO) {
            runCatching {
                val connection = URL(url).openConnection() as HttpURLConnection
                connection.setRequestProperty("Cookie", "${TickerForge.COOKIE}=$key")
                val row = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, type)
                }
                connection.inputStream.use { from ->
                    val to = checkNotNull(app.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, row))
                    checkNotNull(app.contentResolver.openOutputStream(to)).use(from::copyTo)
                }
            }.isSuccess
        }
        Toast.makeText(app, if (ok) "Saved $name to Downloads" else "Could not save $name", Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun Setup(tickerForge: TickerForge, configured: Boolean, onDone: () -> Unit) {
    var apiKey by rememberSaveable { mutableStateOf(tickerForge.apiKey) }
    var secret by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            status = "Importing…"
            scope.launch { status = tickerForge.importDatabase(uri) ?: "Imported. What was here before is kept beside it." }
        }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = ScreenGutter), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        NfCard {
            Text("Kite Connect", style = MaterialTheme.typography.titleSmall)
            Text(
                "Live prices, holdings and history come from your own Kite app at developers.kite.trade. Its redirect URL must be ${TickerForge.URL}/. The keys stay on this phone.",
                style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(vertical = 6.dp),
            )
            OutlinedTextField(apiKey, { apiKey = it.trim() }, label = { Text("API key") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                secret, { secret = it.trim() }, label = { Text(if (configured) "Replace the API secret" else "API secret") }, singleLine = true,
                visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
            )
            PrimaryButton(
                "Save and open", { tickerForge.setKeys(apiKey, secret); onDone() },
                Modifier.fillMaxWidth().padding(top = 10.dp), enabled = apiKey.isNotBlank() && secret.isNotBlank(),
            )
        }
        NfCard {
            Text("Bring your Mac's data", style = MaterialTheme.typography.titleSmall)
            Text(
                "Copy data/tickerforge.db from the TickerForge folder to this phone, then pick it. Watchlist, journal, paper trades, alerts and drawings come across, and replace what is here.",
                style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(vertical = 6.dp),
            )
            TonalButton("Choose tickerforge.db", { pick.launch(arrayOf("*/*")) }, Modifier.fillMaxWidth())
            status?.let { Text(it, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 6.dp)) }
        }
        TonalButton(if (configured) "Back to TickerForge" else "Look around without Kite", onDone, Modifier.fillMaxWidth())
    }
}
