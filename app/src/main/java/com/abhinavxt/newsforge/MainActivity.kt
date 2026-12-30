package com.abhinavxt.newsforge

import androidx.compose.runtime.CompositionLocalProvider
import com.abhinavxt.newsforge.ui.crash.CrashNotice
import com.abhinavxt.newsforge.ui.feed.LocalStoryBriefs
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import androidx.core.net.toUri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import com.abhinavxt.newsforge.core.appearance.TextSize
import com.abhinavxt.newsforge.core.home.HomePins
import com.abhinavxt.newsforge.core.home.LauncherShortcut
import com.abhinavxt.newsforge.core.home.LauncherShortcuts
import com.abhinavxt.newsforge.core.home.PinScreen
import com.abhinavxt.newsforge.ui.LockScreen
import com.abhinavxt.newsforge.ui.NewsForgeRoot
import com.abhinavxt.newsforge.ui.reader.ReaderDeps
import com.abhinavxt.newsforge.ui.theme.NewsForgeTheme
import com.abhinavxt.newsforge.ui.theme.ThemeState
import com.abhinavxt.newsforge.widget.ShortcutPublisher

class MainActivity : ComponentActivity() {

    /** Symbol from a tapped event reminder, consumed once by the composition. */
    private val pendingSymbol = mutableStateOf<String?>(null)
    private val pendingDesk = mutableStateOf(false)
    private val pendingBrief = mutableStateOf(false)
    private val pendingReview = mutableStateOf(false)
    private val pendingWords = mutableStateOf(false)
    private val pendingLogin = mutableStateOf(false)
    private val pendingScan = mutableStateOf<com.abhinavxt.newsforge.data.ScanAlert?>(null)
    private val pendingStoryLink = mutableStateOf<String?>(null)
    private val pendingScreen = mutableStateOf<PinScreen?>(null)

    /**
     * Registered unconditionally, because `registerForActivityResult` must be called
     * before the activity is STARTED. Gating the registration itself on the SDK level is
     * a common way to get an IllegalStateException on the branch that does need it.
     */
    private val requestNotifications =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* no-op */ }

    /**
     * The reader's text size goes into the activity's own configuration, not the Compose
     * theme: dialogs, sheets and menus are separate windows that read their font scale from
     * here. Changing it therefore recreates the activity, as changing the phone's does.
     */
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        val choice = (newBase.applicationContext as NewsForgeApp).container.appearancePreferences.textSize
        if (choice == TextSize.DEFAULT) return
        applyOverrideConfiguration(
            Configuration().apply { fontScale = TextSize.scale(newBase.resources.configuration.fontScale, choice) },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        askForNotificationsIfNeeded()
        val container = (application as NewsForgeApp).container
        handleAlertIntent(intent)
        // Before the first frame, so the app never flashes the default theme on its way
        // to the chosen one.
        ThemeState.current = container.appearancePreferences.theme
        ThemeState.mode = container.appearancePreferences.mode
        // Read here as well as by the theme composable, which only learns it after the
        // first frame — too late to stop a light phone flashing the dark palette.
        ThemeState.systemDark = (resources.configuration.uiMode and
            Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        setContent {
            NewsForgeTheme {
                val locked by container.appLock.locked.collectAsState()
                val lockOn by container.appLock.enabled.collectAsState()
                LaunchedEffect(lockOn) { hideFromRecents(lockOn) }
                val pages = rememberSaveableStateHolder()
                if (locked) {
                    LockScreen(onUnlock = { container.appLock.unlock(this@MainActivity) })
                    SideEffect { findViewById<View>(android.R.id.content).alpha = 1f }
                } else {
                    // Held so unlocking returns to the page the reader left.
                    pages.SaveableStateProvider("app") {
                        CompositionLocalProvider(
                            LocalStoryBriefs provides { clusterId, title ->
                                container.repository.storyBrief(clusterId, title)
                            },
                        ) {
                            NewsForgeRoot(
                                repository = container.repository,
                                deskRepository = container.deskRepository,
                                quoteRepository = container.quoteRepository,
                                candleRepository = container.candleRepository,
                                symbolDirectory = container.symbolDirectory,
                                priceHistoryRepository = container.priceHistoryRepository,
                                volumeHistoryRepository = container.volumeHistoryRepository,
                                instrumentRepository = container.instrumentRepository,
                                alertPreferences = container.alertPreferences,
                                deskPreferences = container.deskPreferences,
                                watchPreferences = container.watchPreferences,
                                appearancePreferences = container.appearancePreferences,
                                narrator = container.narrator,
                                readerDeps = ReaderDeps(
                                    reader = container.readerRepository,
                                    news = container.repository,
                                    saved = container.savedArticles,
                                    preferences = container.readerPreferences,
                                    lexicon = container::lexicon,
                                ),
                                savedArticles = container.savedArticles,
                                priceAlertRepository = container.priceAlertRepository,
                                marketDataRepository = container.marketDataRepository,
                                scanPreferences = container.scanPreferences,
                                tradingPreferences = container.tradingPreferences,
                                researchRepository = container.researchRepository,
                                ipoRepository = container.ipoRepository,
                                chartPreferences = container.chartPreferences,
                                marketExtrasRepository = container.marketExtrasRepository,
                                strengthRepository = container.strengthRepository,
                                backtestRepository = container.backtestRepository,
                                holdingsRepository = container.holdingsRepository,
                                app = container,
                                openSymbol = pendingSymbol.value,
                                onSymbolConsumed = { pendingSymbol.value = null },
                                openDesk = pendingDesk.value,
                                onDeskConsumed = { pendingDesk.value = false },
                                openBrief = pendingBrief.value,
                                onBriefConsumed = { pendingBrief.value = false },
                                openReview = pendingReview.value,
                                onReviewConsumed = { pendingReview.value = false },
                                openWords = pendingWords.value,
                                onWordsConsumed = { pendingWords.value = false },
                                openStoryLink = pendingStoryLink.value,
                                onStoryLinkConsumed = { pendingStoryLink.value = null },
                                openLogin = pendingLogin.value,
                                onLoginConsumed = { pendingLogin.value = false },
                                openScan = pendingScan.value,
                                onScanConsumed = { pendingScan.value = null },
                                openScreen = pendingScreen.value,
                                onScreenConsumed = { pendingScreen.value = null },
                            )
                        }
                    }
                    CrashNotice((application as NewsForgeApp).crashLog)
                }
            }
        }
        // A window kept by recreate(), as after a change of text size, goes back to fitting
        // the content between the system bars, leaving them dark. Compose handles the insets.
        (findViewById<View>(android.R.id.content).parent as? View)?.fitsSystemWindows = false
    }

    override fun onStart() {
        super.onStart()
        ShortcutPublisher.foregrounded()
        val container = (application as NewsForgeApp).container
        container.kiteRepository.goLive()
        val lock = container.appLock
        val before = lock.locked.value
        lock.returned()
        // The last frame is still up until the lock screen draws over it.
        if (lock.locked.value && !before) findViewById<View>(android.R.id.content).alpha = 0f
    }

    override fun onStop() {
        (application as NewsForgeApp).container.run {
            appLock.left()
            kiteRepository.pause()
        }
        super.onStop()
    }

    private fun hideFromRecents(hide: Boolean) {
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!hide)
        else if (hide) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    override fun onDestroy() {
        // Leaving the app ends listening; a rotation, which also destroys the activity,
        // must not.
        if (isFinishing) (application as NewsForgeApp).container.narrator.shutdown()
        super.onDestroy()
    }

    /**
     * Fires when an alert is tapped while the app is already running.
     *
     * Requires `launchMode="singleTop"` in the manifest; without it Android creates a
     * second activity instance and this is never called.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAlertIntent(intent)
    }

    private fun handleAlertIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_DESK, false) == true) {
            // Consumed, so a rotation does not send the reader back to the desk tab
            // after they have navigated away from it.
            intent.removeExtra(EXTRA_OPEN_DESK)
            pendingDesk.value = true
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_BRIEF, false) == true) {
            intent.removeExtra(EXTRA_OPEN_BRIEF)
            pendingBrief.value = true
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_REVIEW, false) == true) {
            intent.removeExtra(EXTRA_OPEN_REVIEW)
            pendingReview.value = true
        }
        if (intent?.getBooleanExtra(EXTRA_OPEN_WORDS, false) == true) {
            intent.removeExtra(EXTRA_OPEN_WORDS)
            pendingWords.value = true
        }
        // A flag and nothing else: this activity is exported, so no address or token is taken from it.
        if (intent?.getBooleanExtra(EXTRA_OPEN_LOGIN, false) == true) {
            intent.removeExtra(EXTRA_OPEN_LOGIN)
            pendingLogin.value = true
        }
        intent?.getStringExtra(EXTRA_SCAN)?.let { ruleId ->
            val list = intent.getStringExtra(EXTRA_SCAN_LIST)
            intent.removeExtra(EXTRA_SCAN)
            // This activity is exported: only an alert the reader turned on is opened. Its list is shown, not chosen.
            (application as NewsForgeApp).container.scanPreferences.current().opened(ruleId, list)?.let { pendingScan.value = it }
        }
        // This activity is exported: a screen is opened by a known name, a stock by something shaped like a symbol.
        intent?.getStringExtra(EXTRA_OPEN_SCREEN)?.let { id ->
            intent.removeExtra(EXTRA_OPEN_SCREEN)
            LauncherShortcuts.screen(id)?.let {
                pendingScreen.value = it
                used(LauncherShortcut.Screen(it))
            }
        }
        intent?.getStringExtra(EXTRA_SYMBOL)?.let { symbol ->
            intent.removeExtra(EXTRA_SYMBOL)
            HomePins.stock(symbol)?.let {
                pendingSymbol.value = it.symbol
                // A shortcut's intent says "view"; a notification's, which carries a symbol too, says nothing.
                if (intent.action == Intent.ACTION_VIEW) used(LauncherShortcut.Stock(it.symbol))
            }
        }
        val link = intent?.getStringExtra(EXTRA_STORY_LINK) ?: return
        // Consumed so a configuration change does not reopen the story.
        intent.removeExtra(EXTRA_STORY_LINK)
        // This activity is exported, so any app can hand it this extra. Our own alerts
        // only ever carry article links; anything else is not ours to open.
        if (!isWebLink(link)) return
        intent.getStringExtra(EXTRA_STORY_CLUSTER)?.let { clusterId ->
            intent.removeExtra(EXTRA_STORY_CLUSTER)
            val repository = (application as NewsForgeApp).container.repository
            lifecycleScope.launch {
                runCatching { repository.markRead(clusterId) }
            }
        }
        pendingStoryLink.value = link
    }

    /** Tells the launcher, which ranks what it suggests by use. */
    private fun used(shortcut: LauncherShortcut) {
        runCatching { ShortcutManagerCompat.reportShortcutUsed(this, shortcut.id) }
    }

    /**
     * Asked once, on launch, with no rationale dialog.
     *
     * A pre-prompt would be right for a permission the user might not expect, but a news
     * app asking to send news alerts explains itself, and Android already stops asking
     * after two refusals.
     */
    private fun askForNotificationsIfNeeded() {
        if (Build.VERSION.SDK_INT < 33) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) requestNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun isWebLink(link: String): Boolean =
        link.toUri().scheme?.lowercase() in setOf("http", "https")

    companion object {
        const val EXTRA_STORY_LINK = "story_link"
        const val EXTRA_STORY_CLUSTER = "story_cluster"
        const val EXTRA_SYMBOL = "symbol"

        /** Set by a notification whose detail is in the Desk log. */
        const val EXTRA_OPEN_DESK = "open_desk"

        /** The scan and list of a tapped scan alert. */
        const val EXTRA_SCAN = "scan"
        const val EXTRA_SCAN_LIST = "scan_list"

        /** Set by the morning brief's notification. */
        const val EXTRA_OPEN_BRIEF = "open_brief"

        /** Set by the weekly review's notification. */
        const val EXTRA_OPEN_REVIEW = "open_weekly_review"

        /** Set by the notification of words found in filings. */
        const val EXTRA_OPEN_WORDS = "open_filing_words"

        /** Set by the morning's Zerodha login reminder. */
        const val EXTRA_OPEN_LOGIN = "open_zerodha_login"

        /** A [PinScreen] id, set by the launcher shortcuts. */
        const val EXTRA_OPEN_SCREEN = "open_screen"
    }
}
