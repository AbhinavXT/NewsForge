package com.abhinavxt.newsforge.ui.kite

import android.annotation.SuppressLint
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.kite.LoginPrompt
import com.abhinavxt.newsforge.data.AlertPreferences
import com.abhinavxt.newsforge.data.KiteRepository
import com.abhinavxt.newsforge.ui.components.IconCircleButton
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.PrimaryButton
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.theme.QuoteDown
import kotlinx.coroutines.launch
import java.util.UUID

/** The day's login and nothing else; [onLoggedIn] is called once there is one. */
@Composable
fun ZerodhaLoginScreen(kite: KiteRepository, onLoggedIn: () -> Unit, onBack: () -> Unit) {
    val loggedIn by kite.loggedIn.collectAsStateWithLifecycle()
    var attempt by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    fun again() { error = null; attempt++ }
    // Asked again, as the flag can be left over from yesterday.
    LaunchedEffect(loggedIn) { if (loggedIn && kite.checkLogin()) onLoggedIn() }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ScreenHeader("Log in to Zerodha", onBack = onBack, subtitle = "On Zerodha's own page", actions = {
                IconCircleButton(R.drawable.ic_refresh, "Load the login page again", { again() }, enabled = !busy)
            })
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding()) {
            val failed = error
            if (busy) {
                LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = ScreenGutter))
            } else if (failed != null) {
                Text(failed, color = QuoteDown, modifier = Modifier.padding(ScreenGutter))
                PrimaryButton("Try again", { again() }, Modifier.fillMaxWidth().padding(horizontal = ScreenGutter))
            } else key(attempt) {
                LoginPage(kite.apiKey, Modifier.fillMaxSize(), onProblem = { error = it }) { token ->
                    busy = true
                    // Stays busy after a success, or the page would load again on its way out.
                    scope.launch { error = kite.finishLogin(token); busy = error == null }
                }
            }
        }
    }
}

/** At the top of Markets while the day's login is missing. */
@Composable
fun ZerodhaLoginCard(kite: KiteRepository, preferences: AlertPreferences, onLogin: () -> Unit) {
    val loggedIn by kite.loggedIn.collectAsStateWithLifecycle()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var dismissed by remember { mutableLongStateOf(preferences.loginCardDismissedDay) }
    // The day can have changed while the app sat in the background.
    LifecycleResumeEffect(kite) {
        kite.checkLogin()
        now = System.currentTimeMillis()
        onPauseOrDispose { }
    }
    if (!LoginPrompt.showCard(kite.hasKeys, loggedIn, dismissed, now)) return
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PrimaryButton("Log in to Zerodha", onLogin, Modifier.weight(1f))
            IconCircleButton(
                R.drawable.ic_close, "Hide the Zerodha login for today",
                { dismissed = LoginPrompt.day(now); preferences.loginCardDismissedDay = dismissed },
                Modifier.padding(start = 8.dp),
            )
        }
    }
}

/** Zerodha's own login page. The one-time token in the address it ends on is all this app takes from it. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
private fun LoginPage(apiKey: String, modifier: Modifier, onProblem: (String) -> Unit, onToken: (String) -> Unit) = AndroidView(
    factory = { context ->
        val state = UUID.randomUUID().toString()
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            webViewClient = object : WebViewClient() {
                private var done = false
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val host = request.url.host.orEmpty()
                    if (host == "zerodha.com" || host.endsWith(".zerodha.com") || host == "kite.trade" || host.endsWith(".kite.trade")) return false
                    val token = request.url.takeIf { it.isHierarchical && request.isForMainFrame }?.getQueryParameter("request_token")
                    if (token != null && !done) {
                        done = true
                        // A token from anywhere else could sign the reader in to someone else's account.
                        if (request.url.getQueryParameter(LoginPrompt.STATE) == state) onToken(token)
                        else onProblem("That login did not come from this page, so it was not used. Try again.")
                    }
                    // Nothing else belongs in this window.
                    return true
                }
            }
            loadUrl(LoginPrompt.url(apiKey, state))
        }
    },
    onRelease = WebView::destroy,
    // A web view paints outside its own box, over the title.
    modifier = modifier.clipToBounds(),
)
