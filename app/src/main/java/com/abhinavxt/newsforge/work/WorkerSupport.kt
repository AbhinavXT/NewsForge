package com.abhinavxt.newsforge.work

import com.abhinavxt.newsforge.core.desk.DeskTag
import com.abhinavxt.newsforge.data.ingest.Retention
import com.abhinavxt.newsforge.data.WordAlertRepository
import com.abhinavxt.newsforge.core.notify.WordMatch
import com.abhinavxt.newsforge.core.notify.WordAlerts
import com.abhinavxt.newsforge.core.sync.fetchWithin
import com.abhinavxt.newsforge.core.sync.ringEach
import com.abhinavxt.newsforge.core.sync.quotePass
import com.abhinavxt.newsforge.core.sync.QuoteSteps
import com.abhinavxt.newsforge.core.sync.TickBudget
import com.abhinavxt.newsforge.core.notify.LiveAlertGate
import com.abhinavxt.newsforge.core.kite.LoginPrompt
import com.abhinavxt.newsforge.core.notify.WatchTier
import com.abhinavxt.newsforge.core.notify.AlertCandidate
import android.util.Log
import com.abhinavxt.newsforge.core.mute.MuteRule
import com.abhinavxt.newsforge.core.mute.MuteRules
import com.abhinavxt.newsforge.core.notify.AlertSettings
import com.abhinavxt.newsforge.core.notify.BoardAlerts
import com.abhinavxt.newsforge.core.desk.BoardSnapshot
import com.abhinavxt.newsforge.core.desk.DeskNotice
import com.abhinavxt.newsforge.core.desk.Notables
import com.abhinavxt.newsforge.core.desk.ScreenResult
import com.abhinavxt.newsforge.data.askLiveQuotes
import com.abhinavxt.newsforge.data.NotEnoughMemory
import com.abhinavxt.newsforge.data.ScanUniverse
import com.abhinavxt.newsforge.data.over
import com.abhinavxt.newsforge.data.scanAlone
import com.abhinavxt.newsforge.data.scanSymbols
import com.abhinavxt.newsforge.core.scan.PriceLoad
import com.abhinavxt.newsforge.core.notify.CompanyAlertLevel
import com.abhinavxt.newsforge.core.notify.NotificationPolicy
import com.abhinavxt.newsforge.core.quote.PriceAlerts
import com.abhinavxt.newsforge.di.AppContainer
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.ScanAlerts
import com.abhinavxt.newsforge.core.rank.MarketPhase
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.abhinavxt.newsforge.core.sync.TickLimits
import com.abhinavxt.newsforge.core.sync.TickSteps
import com.abhinavxt.newsforge.core.sync.tick
import kotlinx.coroutines.withTimeoutOrNull
import com.abhinavxt.newsforge.data.model.SyncReport

/**
 * Runs a step that is allowed to fail without taking the worker down with it.
 *
 * Deliberately not `runCatching`. That catches `Throwable`, which includes
 * `CancellationException` — so wrapping a suspend call in it turns "this worker was
 * stopped" into "that step failed" and lets the caller carry on inside a scope that is
 * already dead. In a polling loop that means the loop keeps going until something else
 * happens to throw, and the failure is logged as if the network had misbehaved.
 *
 * Inline, so the lambda can suspend and so cancellation still propagates from inside it.
 *
 * @return the value, or null when the step failed.
 */
internal inline fun <T> tolerate(tag: String, what: String, block: () -> T): T? =
    try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(tag, "$what failed", e)
        null
    }

private val tickTurn = Mutex()

/**
 * The checks both the live watch and the background sync make, one caller at a time: most of
 * them read what was already sent, post, then record it, so two at once would ring twice.
 *
 * Given up after [TickBudget.TICK_MS], so a string of slow NSE calls cannot hold the lock until
 * WorkManager stops the sync with its own alerts unsent.
 *
 * @return the refresh's report, or null when it failed or never got to run.
 */
internal suspend fun runWatchTick(container: AppContainer): SyncReport? = tickTurn.tick(
    TickLimits(TickBudget.TICK_MS, TickBudget.BOARD_MS, TickBudget.WARM_UP_MS),
    TickSteps(
        before = {
            // Exposure first. The tiers decide who gets alerted and how loudly, so positions
            // read after the refresh would judge this poll's headlines against the previous
            // ones. They are read at most every quarter hour (sooner after a failure), so
            // something just opened or closed can take that long to count.
            tolerate(TAG_TICK, "rebase") { container.candleRepository.rebasePending() }
            tolerate(TAG_TICK, "login reminder") { remindZerodhaLogin(container) }
            syncPositions(container)
        },
        refresh = { tolerate(TAG_TICK, "refresh") { container.repository.refresh() } },
        stories = {
            tolerate(TAG_TICK, "alerts") { postStoryAlerts(container) }
            tolerate(TAG_TICK, "filing words") { ringWordAlerts(container) }
        },
        preOpen = { tolerate(TAG_TICK, "pre-open") { checkPreOpen(container) } },
        quotes = { syncQuotes(container) },
        board = { scanFollowedBoard(container) },
        setUps = {
            tolerate(TAG_TICK, "set-ups") { postLiveSetups(container) }
            // After them, so that they keep their time; it finds their keys and skips what they rang. Once the
            // market is closed the sync checks these alerts after the tick, with more time.
            if (MarketClock.phase(System.currentTimeMillis()) == MarketPhase.OPEN) tolerate(TAG_TICK, "scan alerts") { checkScanAlerts(container) }
        },
        warmUp = { warmCandles(container) },
    ),
)

private const val TAG_TICK = "Tick"

/** One for the process, so that the sync and the live watch take turns. */
private val scanAlerts = ScanAlertRunner()

internal suspend fun checkScanAlerts(container: AppContainer, limitMillis: Long = TickBudget.SCAN_ALERTS_MS) {
    if (container.scanPreferences.current().activeAlerts().isEmpty()) return
    scanAlerts.run(scanAlertSteps(container), limitMillis)
}

private fun scanAlertSteps(container: AppContainer): ScanAlertSteps {
    val preferences = container.scanPreferences
    val repository = container.repository
    return ScanAlertSteps(
            preferences, container.scanAlertStore, container.scanFiles, container.factsRepository,
            followed = { repository.watchlistSymbols().keys },
            members = container.marketDataRepository::members,
            stored = { container.candleRepository.dailySeries(it, finalOnly = true).first() },
            today = container.quoteRepository::today,
            events = container::priceEventsNow,
            rung = { repository.alreadyNotified(System.currentTimeMillis() - LINK_DEDUPE_MS) },
            mark = repository::markNotified,
            forget = repository::forgetScanAlerts,
            mayRing = {
                container.notifier.canPostScanAlerts() &&
                    !NotificationPolicy.isQuiet(System.currentTimeMillis(), container.alertPreferences.settings())
            },
            hears = {
                val mutes = repository.muteRulesNow()
                val levels = repository.alertLevelsNow()
                val heard: (String, String) -> Boolean = { symbol, title -> LiveAlertGate.hears(symbol, title, mutes, levels) }
                heard
            },
            notify = { alert, session, title, text -> container.notifier.postScanAlert(alert.ruleId, alert.list.name, session.toEpochDay(), title, text) },
            log = { log(container, listOf(it)) },
            failed = { Log.w(TAG_TICK, "scan alert failed", it) },
            settle = { container.finishScanEdits() },
    )
}

/**
 * Called for a stock whose daily history has changed scale, before anything more is judged: what the alerts,
 * strategies, scans and notes held of it is worked out again from the bars as they now are, so that nothing
 * rings because of the change and what happens after it still does.
 */
internal suspend fun rebase(container: AppContainer, symbol: String) {
    val bars = container.candleRepository.dailySeries(listOf(symbol), finalOnly = true).first()[symbol].orEmpty()
    val events = container.priceEventRepository.held()
    container.indicatorAlertRepository.rebase(symbol, bars, events?.let { it::between }, java.time.Instant.ofEpochMilli(System.currentTimeMillis()).atZone(MarketClock.ZONE).toLocalDate())
    container.strategyRepository.rebase(symbol, bars)
    container.strengthRepository.restated(symbol)
    scanAlerts.rebase(scanAlertSteps(container), symbol)
    rebaseNote(noteCheckSteps(container), symbol)
}

/** [fetch] first and [read] after it: a fetch can repair a history, and with it what an alert was last judged. */
internal suspend fun <T> readAfter(read: () -> List<com.abhinavxt.newsforge.core.scan.IndicatorAlert>, fetch: suspend (List<com.abhinavxt.newsforge.core.scan.IndicatorAlert>) -> T): Pair<List<com.abhinavxt.newsforge.core.scan.IndicatorAlert>, T> {
    val fetched = fetch(read())
    return read() to fetched
}

/**
 * [checkScanAlerts] outside a tick, taking the tick's turn so that the live scan alerts cannot post beside it.
 * [elapsed] is how long the sync has run.
 */
internal suspend fun checkScanAlertsInTurn(container: AppContainer, elapsed: Long) = tickTurn.withAlerts(container.scanPreferences) {
    checkScanAlerts(container, TickBudget.scanAlertsMillis(open = MarketClock.phase(System.currentTimeMillis()) == MarketPhase.OPEN, elapsed))
}

/** Without an alert on, nothing runs and nothing is waited for. */
internal suspend fun Mutex.withAlerts(preferences: com.abhinavxt.newsforge.data.ScanPreferences, block: suspend () -> Unit) {
    if (preferences.current().activeAlerts().isNotEmpty()) withLock { block() }
}

/** The company pages the followed stocks' company alerts read. */
internal suspend fun loadScanAlertPages(container: AppContainer) {
    loadAlertPages(
        container.scanPreferences,
        container.scanAlertStore,
        { container.repository.watchlistSymbols().keys },
        { _, symbols -> container.factsRepository.refreshPages(symbols) },
    )
}


/** Brings exposure up to date from the broker, so this pass's alerts are judged against it. */
internal suspend fun syncPositions(container: AppContainer) {
    tolerate(TAG_DESK, "positions") { container.kiteRepository.refreshPositions() }
}

/** Has daily history ready for the followed names, and a few more of the scanned ones. */
internal suspend fun warmCandles(container: AppContainer) {
    val followed = tolerate(TAG_DESK, "watchlist") { container.repository.watchlistSymbols().keys.toList() }
        ?: return
    // A note's condition is judged on the day's close, so those stocks keep their history too.
    val watched = container.researchNoteRepository.records.value.filter { it.condition.isNotEmpty() && it.happened == null }.map { it.symbol }
    tolerate(TAG_DESK, "candle warm-up") { container.candleRepository.warm((followed + watched).distinct()) }
    // The scan universe's other names after the followed ones, a few per sync, so an
    // index fills in over a morning without crowding out the names actually followed.
    tolerate(TAG_DESK, "universe warm-up") {
        // The whole market is priced from NSE's daily files alone, never a stock at a time.
        if (container.scanPreferences.current().universe == ScanUniverse.ALL) return@tolerate
        val extra = scanUniverse(container) - followed.toSet()
        val kite = container.kiteRepository.hasHistory
        if (extra.isNotEmpty()) container.candleRepository.warm(extra.toList(), max = if (kite) UNIVERSE_WARM_WITH_KITE else UNIVERSE_WARM_PER_SYNC, upToLastClose = kite)
    }
}

/** Writes to the Desk log; a notice already there is left alone. */
private suspend fun log(container: AppContainer, notices: List<DeskNotice>): List<DeskNotice> =
    tolerate(TAG_DESK, "desk log") { container.deskRepository.add(notices) }.orEmpty()

/**
 * After the close: insider trades and delivery spikes on held and followed stocks, each logged
 * once and summed up in one quiet notification.
 *
 * Insiders are read once a session, over a week so a missed or failed day is caught later.
 * Delivery is asked again each sync until NSE has published the session's file.
 */
internal suspend fun checkNotables(container: AppContainer) {
    val now = System.currentTimeMillis()
    if (MarketClock.phase(now) == MarketPhase.OPEN) return
    val close = MarketClock.lastCloseMillis(now)
    if (now - close < AFTER_CLOSE_MS) return
    val day = java.time.Instant.ofEpochMilli(close).atZone(MarketClock.ZONE).toLocalDate()
    val preferences = container.alertPreferences
    val wantInsiders = preferences.insiderDay != day.toEpochDay()
    val wantDelivery = preferences.deliveryDay != day.toEpochDay()
    if (!wantInsiders && !wantDelivery) return
    val followed = container.holdingsRepository.symbols() + container.repository.watchlistSymbols().keys
    if (followed.isEmpty()) return

    val found = ArrayList<Pair<String, DeskNotice>>()
    if (wantInsiders) {
        tolerate(TAG_DESK, "insider trades") {
            val held = container.holdingsRepository.symbols() +
                container.repository.watchlistSymbols().filterValues { it.order > WatchTier.WATCHING.order }.keys
            val batch = Notables.insiderBatch(held, followed, preferences.insiderCursor)
            log(container, listOfNotNull(batch.notice))
            val book = container.marketExtrasRepository.insiderBook(batch.symbols, days = batch.days)
            for (notice in Notables.insiders(book.trades, followed, now - batch.days * DAY_MS)) {
                found += notice.title.orEmpty().substringBefore(' ') to notice
            }
            preferences.insiderDay = day.toEpochDay()
            preferences.insiderCursor = batch.nextCursor
        }
    }
    if (wantDelivery) {
        tolerate(TAG_DESK, "delivery") {
            // Read once: each call may wait for the files.
            val files = container.deliveryRepository.sessions().days.values
            val history = followed.associateWith { symbol -> files.mapNotNull { it[symbol.trim().uppercase()] } }
            for (notice in Notables.delivery(history, day)) found += notice.title.orEmpty().substringBefore(' ') to notice
            if (history.values.any { it.lastOrNull()?.day == day }) preferences.deliveryDay = day.toEpochDay()
        }
    }

    val fresh = log(container, found.map { it.second }).toSet()
    val settings = preferences.settings()
    if (fresh.isEmpty() || !settings.enabled || NotificationPolicy.isQuiet(now, settings)) return
    val repository = container.repository
    val mutes = repository.muteRulesNow()
    val levels = repository.alertLevelsNow()
    val lines = found.filter { (symbol, notice) ->
        notice in fresh && levels[symbol] != CompanyAlertLevel.SILENT && !MuteRules.isMuted("", notice.title.orEmpty(), listOf(symbol), mutes)
    }.map { (_, notice) -> "${notice.title}: ${notice.body}" }
    if (lines.isNotEmpty()) {
        container.notifier.postScanDigest(com.abhinavxt.newsforge.core.notify.AlertType.NOTABLES, "Insider trades and delivery on your stocks", lines.take(6), morning = false, id = com.abhinavxt.newsforge.notify.Notifier.NOTABLES_ID, openDesk = true)
    }
}

private const val UNIVERSE_WARM_PER_SYNC = 6

/** One quick request a stock, about half a minute in all. */
private const val UNIVERSE_WARM_WITH_KITE = 60

/** Every name the scans cover: the watchlist, plus the chosen list's stocks. */
internal suspend fun scanUniverse(container: AppContainer): Set<String> = scanSymbols(
    container.scanPreferences.current().universe,
    container.repository.watchlistSymbols().keys,
    container.marketDataRepository::members,
    container.scanFiles,
)

/**
 * The newest [sessions] of NSE's daily files: on Wi-Fi for a scan list Zerodha does not serve, and on any
 * network the month and then the day's file that the alerts need.
 * What is already held is not asked for again, so this is also the evening's top-up.
 */
internal suspend fun loadDailyFiles(container: AppContainer, sessions: Int = PriceLoad.ALL) = loadDailyFiles(
    container.sessionFileRepository, sessions, container.scanPreferences::current,
    { container.kiteRepository.hasHistory }, container.unmetered, dayFiles,
)

/** When a file not out yet was last asked for on behalf of the alerts or the digest. */
internal class DayFileTurn {
    @Volatile var askedAt = 0L

    /** At most once an hour. */
    fun take(now: Long): Boolean = (now - askedAt !in 0 until HOUR_MS).also { if (it) askedAt = now }
}

private val dayFiles = DayFileTurn()

internal suspend fun loadDailyFiles(
    files: com.abhinavxt.newsforge.data.SessionFileRepository, sessions: Int, settings: () -> com.abhinavxt.newsforge.data.ScanSettings,
    zerodha: () -> Boolean, unmetered: () -> Boolean, turn: DayFileTurn, now: Long = System.currentTimeMillis(),
) {
    // On mobile data the chosen list loads only while its page is open, or at the reader's word.
    fun chosen(): Boolean = pageFiles(settings().universe, zerodha(), unmetered()) == PriceLoad.ALL
    // Asked before each file: the phone may leave Wi-Fi, or the reader choose another list.
    fun limit(): Int = minOf(sessions, if (chosen()) PriceLoad.ALL else alertFiles(settings(), zerodha(), unmetered()))
    val wanted = limit()
    if (wanted == 0) return
    // Once the month is held, all an alert waits for is the day's file, which may not be out for hours.
    if (!chosen() && kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { files.run().size } >= wanted && !turn.take(now)) return
    files.load(wanted, ::limit)
}

/** What the page of [list] loads, as [PriceLoad.wanted]. */
internal fun pageFiles(list: ScanUniverse, zerodha: Boolean, unmetered: Boolean, restAsked: Boolean = false): Int =
    PriceLoad.wanted(list != ScanUniverse.FOLLOWED, list == ScanUniverse.ALL, zerodha, unmetered, restAsked)

/**
 * What the alerts need of the files; 0 without one. Every alert is judged on the official closes, which only
 * the day's file has; a list whose stocks have no history of their own needs the older ones too.
 */
internal fun alertFiles(settings: com.abhinavxt.newsforge.data.ScanSettings, zerodha: Boolean, unmetered: Boolean, restAsked: Boolean = false): Int =
    settings.activeAlerts().maxOfOrNull { (_, alert) ->
        // Zerodha's history is warmed for the chosen list alone, and Nifty 500 holds the smaller ones.
        val served = zerodha && !restAsked && (alert.list == settings.universe || settings.universe == ScanUniverse.NIFTY_500)
        maxOf(PriceLoad.FIRST, pageFiles(alert.list, served, unmetered, restAsked))
    } ?: 0

/** What the files must hold for the page of [list] and for each list with an alert. */
internal fun filesWanted(
    settings: com.abhinavxt.newsforge.data.ScanSettings, zerodha: Boolean, unmetered: Boolean,
    list: ScanUniverse = settings.universe, restAsked: Boolean = false,
): Int = maxOf(pageFiles(list, zerodha, unmetered, restAsked), alertFiles(settings, zerodha, unmetered, restAsked))

/**
 * Company pages of the followed stocks for the company scans with an alert: asked for once a day, one at a
 * time at the usual pace, for at most [ALERT_PAGES_MS]. That is some 40 of them; the others have their turn
 * the next day, and a page counts for a week. After the close of a session, or on any day and at any hour while
 * one of these alerts has no check of the last finished session, as when it was turned on at a weekend.
 */
internal suspend fun loadAlertPages(
    preferences: com.abhinavxt.newsforge.data.ScanPreferences,
    store: com.abhinavxt.newsforge.data.ScanAlertStore,
    followed: suspend () -> Set<String>,
    fill: suspend (List<com.abhinavxt.newsforge.core.scan.ScanRule>, Set<String>) -> Unit,
    now: Long = System.currentTimeMillis(),
) {
    val alerts = preferences.current().activeAlerts().filter { (rule, alert) -> alert.list == ScanUniverse.FOLLOWED && rule.needsAccounts }
    val today = com.abhinavxt.newsforge.core.scan.ScanDigest.dayOf(now)
    if (alerts.isEmpty() || preferences.lastAlertPagesDay == today) return
    val session = MarketClock.lastFinal(now).first
    if (!MarketClock.isClosedAndSettled(now) && alerts.all { (rule, alert) -> store.read(alert).let { !ScanAlerts.needsBaseline(it, rule) && it!!.session >= session } }) return
    val symbols = followed()
    if (symbols.isEmpty()) return
    preferences.lastAlertPagesDay = today
    withTimeoutOrNull(ALERT_PAGES_MS) { fill(alerts.map { it.first }, symbols) }
}

private const val ALERT_PAGES_MS = 90_000L

/**
 * Off Wi-Fi, the few newest files (about 130 KB each) that the whole market's closing digest waits for,
 * tried once an hour. The rest of the year stays for Wi-Fi or the reader's word.
 */
internal suspend fun loadDigestFiles(container: AppContainer) {
    val preferences = container.scanPreferences
    val settings = preferences.current()
    val now = System.currentTimeMillis()
    if (container.unmetered() || !digestFilesWanted(settings, now, preferences.lastCloseDay)) return
    if (!dayFiles.take(now)) return
    container.sessionFileRepository.load(MOBILE_SESSIONS)
}

/** For the whole market's closing digest while it is due; [loadDailyFiles] sees to the alerts. */
internal fun digestFilesWanted(settings: com.abhinavxt.newsforge.data.ScanSettings, now: Long, lastCloseDay: Long): Boolean =
    settings.universe == ScanUniverse.ALL && (settings.closeDigest || settings.paperTrade) &&
        com.abhinavxt.newsforge.core.scan.ScanDigest.isDue(com.abhinavxt.newsforge.core.scan.ScanDigest.Kind.CLOSE, now, lastCloseDay)

private const val MOBILE_SESSIONS = 5
private const val HOUR_MS = 60L * 60 * 1000

/** After the close, today's bar for every stock in the scanned index, from one request. */
internal suspend fun addIndexSession(container: AppContainer) {
    val preferences = container.scanPreferences
    val index = preferences.current().universe.index ?: return
    val now = System.currentTimeMillis()
    val today = com.abhinavxt.newsforge.core.scan.ScanDigest.dayOf(now)
    if (preferences.lastBarsDay == today || com.abhinavxt.newsforge.core.rank.MarketClock.phase(now) != com.abhinavxt.newsforge.core.rank.MarketPhase.POST_CLOSE) return
    // Closing prices are settled some minutes after the bell.
    if (now - com.abhinavxt.newsforge.core.rank.MarketClock.lastCloseMillis(now) < AFTER_CLOSE_MS) return
    val quotes = container.marketDataRepository.indexQuotes(index)
        .filter { q -> q.timestampMillis?.let { com.abhinavxt.newsforge.core.scan.ScanDigest.dayOf(it) } == today }
    if (quotes.isEmpty()) return
    container.candleRepository.addSession(quotes)
    preferences.lastBarsDay = today
}

/**
 * Sends the morning and closing scan digests, each once per weekday after its hour.
 *
 * Reports on the digest rules — the ready-made pipes unless the reader picked others —
 * plus any pipes the reader built. Marked as sent even when nothing fired: "nothing
 * today" is an answer, and asking again every
 * fifteen minutes would only send whatever crept in late.
 */
internal suspend fun postScanDigests(container: AppContainer) {
    container.finishScanEdits()
    postScanDigests(digestSteps(container))
}

private fun digestSteps(container: AppContainer) = DigestSteps(
    preferences = container.scanPreferences,
    files = container.scanFiles,
    facts = container.factsRepository,
    followed = { container.repository.watchlistSymbols().keys },
    symbols = { scanUniverse(container) },
    stored = { container.candleRepository.dailySeries(it).first() },
    events = container::priceEventsNow,
    closed = { hits, stored, now ->
        trackDigestHits(container, hits, now)
        if (container.scanPreferences.current().paperTrade) {
            val book = container.scanPaperRepository
            val (cash, held) = book.book.value
            val free = com.abhinavxt.newsforge.core.plan.PaperBook.stats(cash, held, emptyMap()).cash
            com.abhinavxt.newsforge.core.plan.ScanTrades.orders(hits, stored, held, free, now).forEach(book::open)
        }
    },
    // The feed's screen chips: what this scan picked out.
    screens = { tolerate(TAG_DESK, "screens") { container.repository.applyScreens(listOf(it)) } },
    log = { log(container, listOf(it)) },
    notify = { title, lines, morning -> container.notifier.postScanDigest(com.abhinavxt.newsforge.core.notify.AlertType.SCAN_DIGEST, title, lines, morning) },
    alertsOn = { container.alertPreferences.enabled },
    rung = { container.repository.alreadyNotified(System.currentTimeMillis() - LINK_DEDUPE_MS) },
)

/** What the scan digests read and tell. */
internal class DigestSteps(
    val preferences: com.abhinavxt.newsforge.data.ScanPreferences,
    val files: com.abhinavxt.newsforge.data.ScanFiles,
    val facts: com.abhinavxt.newsforge.data.FactsRepository,
    val followed: suspend () -> Set<String>,
    /** Every stock scanned. */
    val symbols: suspend () -> Set<String>,
    val stored: suspend (Set<String>) -> Map<String, List<com.abhinavxt.newsforge.core.quote.Candle>>,
    val events: suspend () -> com.abhinavxt.newsforge.data.PriceEvents?,
    /** Follows up the close's hits, on paper too, with the history they came from. */
    val closed: suspend (hits: List<com.abhinavxt.newsforge.core.scan.ScanHit>, stored: Map<String, List<com.abhinavxt.newsforge.core.quote.Candle>>, now: Long) -> Unit,
    val screens: suspend (ScreenResult) -> Unit,
    val log: suspend (DeskNotice) -> Unit,
    /** False when it could not be shown. */
    val notify: (title: String, lines: List<String>, morning: Boolean) -> Boolean,
    val alertsOn: () -> Boolean,
    val clock: () -> Long = System::currentTimeMillis,
    /** The notified table's recent keys, for what a scan alert already rang. */
    val rung: suspend () -> Set<String> = { emptySet() },
)

internal suspend fun postScanDigests(steps: DigestSteps) {
    val preferences = steps.preferences
    val settings = preferences.current()
    val now = steps.clock()
    for (kind in com.abhinavxt.newsforge.core.scan.ScanDigest.Kind.entries) {
        val enabled = when (kind) {
            com.abhinavxt.newsforge.core.scan.ScanDigest.Kind.MORNING -> settings.morningDigest
            com.abhinavxt.newsforge.core.scan.ScanDigest.Kind.CLOSE -> settings.closeDigest || settings.paperTrade
        }
        if (!enabled) continue
        val morning = kind == com.abhinavxt.newsforge.core.scan.ScanDigest.Kind.MORNING
        val last = if (morning) preferences.lastMorningDay else preferences.lastCloseDay
        if (!com.abhinavxt.newsforge.core.scan.ScanDigest.isDue(kind, now, last)) continue

        val wholeMarket = settings.universe == ScanUniverse.ALL
        val rules = digestRules(settings)
        val needs = com.abhinavxt.newsforge.core.scan.ScanDigest.needs(rules)
        val run = if (!morning && wholeMarket) steps.files.run() else emptyList()
        if (!morning && wholeMarket && com.abhinavxt.newsforge.core.scan.ScanDigest.waitsForFiles(now, run, needs)) continue

        val symbols = steps.symbols()
        val stored = steps.stored(symbols)
        val scan = try {
            digestScan(steps, symbols, stored, rules, now)
        } catch (e: NotEnoughMemory) {
            // Said once: the next sync has no more memory than this one.
            val day = com.abhinavxt.newsforge.core.scan.ScanDigest.dayOf(now)
            steps.log(DeskNotice("scan#${kind.name}#$day", DeskTag.SCAN, kind.title, e.message!!))
            if (morning || settings.closeDigest) steps.notify(kind.title, listOf(e.message!!), morning)
            if (morning) preferences.lastMorningDay = day else preferences.lastCloseDay = day
            continue
        }
        // The whole market takes a while: a scan edited or deleted meanwhile is not told of under its old conditions.
        val hits = scan.hits.filter { preferences.isCurrent(it.rule) }
        // Tracked and paper traded only where the stock's history is held, as before the daily files.
        if (!morning) steps.closed(hits.filter { it.symbol in stored }, stored, now)
        steps.screens(ScreenResult(kind.title, hits.map { it.symbol }.distinct(), now))
        val day = com.abhinavxt.newsforge.core.scan.ScanDigest.dayOf(now)
        val dated = !morning && wholeMarket
        val found = com.abhinavxt.newsforge.core.scan.ScanDigest.lines(hits, today = day.takeIf { dated })
        // The closing summary does not repeat what a scan alert has rung; the Desk log keeps it all.
        val alerted = preferences.current().alerts.mapTo(HashSet()) { it.ruleId }
        val rang = if (morning || alerted.isEmpty()) emptySet() else steps.rung()
        val untold = hits.filterNot { hit ->
            hit.fresh && hit.rule.id in alerted && com.abhinavxt.newsforge.core.scan.Intraday.scanAlertKey(
                java.time.LocalDate.ofEpochDay(com.abhinavxt.newsforge.core.scan.ScanDigest.dayOf(hit.barMillis)), hit.symbol, hit.rule.id,
            ) in rang
        }
        val toTell = if (untold.size == hits.size) found else com.abhinavxt.newsforge.core.scan.ScanDigest.lines(untold, today = day.takeIf { dated })
        val today = java.time.LocalDate.ofEpochDay(day)
        val older = if (dated && today !in run) com.abhinavxt.newsforge.core.scan.ScanDigest.olderNote(today, scan.ends, steps.followed()) else null
        val short = if (dated) com.abhinavxt.newsforge.core.scan.ScanDigest.shortNote(run.size, needs) else null
        // Nothing found is no news, unless little could be looked at.
        fun said(picked: List<String>) = if (picked.isEmpty() && short == null) picked
        else listOfNotNull(short, older) + picked + listOfNotNull(com.abhinavxt.newsforge.core.scan.LeftOut.note(scan.leftOut), scan.missing)
        val lines = said(found)
        val notice = said(toTell)
        if (lines.isNotEmpty()) {
            // The hits, then whoever the notes under them name.
            val named = hits.map { it.symbol } + scan.leftOut.map { it.symbol } +
                if (older == null) emptyList() else steps.followed().filter { it in scan.ends }
            steps.log(DeskNotice("scan#${kind.name}#$day", DeskTag.SCAN, kind.title, lines.joinToString("\n"), named))
        }
        if (
            notice.isEmpty() || (!morning && !settings.closeDigest) || steps.notify(kind.title, notice, morning) ||
            // Alerts off: nothing to send, and everything above must still happen only once.
            !steps.alertsOn() ||
            // Some thousands of stocks are scanned once a session, whether or not the phone lets it be shown.
            dated
        ) {
            if (morning) preferences.lastMorningDay = day else preferences.lastCloseDay = day
        }
    }
}

private class DigestScan(
    val hits: List<com.abhinavxt.newsforge.core.scan.ScanHit>,
    val leftOut: List<com.abhinavxt.newsforge.core.scan.LeftOut>,
    val missing: String?,
    /** The newest bar of each stock recent enough to be judged. */
    val ends: Map<String, Long>,
)

/** One stock at a time, so that the whole market fits in memory. */
private suspend fun digestScan(
    steps: DigestSteps,
    symbols: Set<String>,
    stored: Map<String, List<com.abhinavxt.newsforge.core.quote.Candle>>,
    rules: List<com.abhinavxt.newsforge.core.scan.ScanRule>,
    now: Long,
): DigestScan {
    val events = steps.events()
    val series = steps.files.read(symbols).over(symbols, stored, events, now)
    // Whatever may wait for a server comes before the turn.
    val sources = steps.facts.sources(rules)
    return scanAlone {
        val gaps = com.abhinavxt.newsforge.core.scan.EventGaps.all(series, events?.let { it::between })
        val facts = steps.facts.of(rules, series, gaps, sources)
        val hits = ArrayList<com.abhinavxt.newsforge.core.scan.ScanHit>()
        val leftOut = ArrayList<com.abhinavxt.newsforge.core.scan.LeftOut>()
        val ends = HashMap<String, Long>()
        for ((symbol, candles) in series) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val own = facts[symbol].orEmpty()
            val moved = gaps.getValue(symbol)
            candles.lastOrNull()?.openTimeMillis?.takeIf { it >= now - FRESH_BAR_MS }?.let { ends[symbol] = it }
            hits += com.abhinavxt.newsforge.core.scan.ScanEngine.run(symbol, candles, rules, newerThanMillis = now - FRESH_BAR_MS, facts = own, gaps = moved)
            com.abhinavxt.newsforge.core.scan.ScanEngine.leftOut(symbol, candles, rules, now - FRESH_BAR_MS, own, moved).values.firstOrNull()?.let(leftOut::add)
        }
        DigestScan(
            hits.groupBy { it.rule.id }.values.flatMap(com.abhinavxt.newsforge.core.scan.ScanEngine::ranked), leftOut,
            com.abhinavxt.newsforge.core.scan.ScanResults.missingNote(rules, facts, series, now), ends,
        )
    }
}

/**
 * Sends the morning brief once, before the open of each trading day. An empty brief is not
 * marked as sent: unlike a quiet scan it can mean the sources had not answered yet.
 */
internal suspend fun postMorningBrief(container: AppContainer) {
    val briefs = container.morningBriefRepository
    if (!briefs.notify.value || !container.alertPreferences.enabled) return
    val now = System.currentTimeMillis()
    val digest = com.abhinavxt.newsforge.core.scan.ScanDigest
    if (!digest.isDue(com.abhinavxt.newsforge.core.scan.ScanDigest.Kind.MORNING, now, briefs.lastSentDay)) return
    val brief = briefs.build(force = true) ?: return
    if (container.notifier.postMorningBrief(com.abhinavxt.newsforge.core.market.MorningBriefs.lines(brief))) briefs.lastSentDay = digest.dayOf(now)
}

/** Sends the evening wrap once, after the close of each trading day; kept for the next sync when NSE has not answered. */
internal suspend fun postEveningWrap(container: AppContainer) {
    val briefs = container.morningBriefRepository
    val now = System.currentTimeMillis()
    val digest = com.abhinavxt.newsforge.core.scan.ScanDigest
    if (!container.alertPreferences.enabled || !briefs.wrapNotify.value || !digest.isDue(com.abhinavxt.newsforge.core.scan.ScanDigest.Kind.CLOSE, now, briefs.lastWrapDay)) return
    val wrap = briefs.wrap() ?: return
    if (wrap.empty || container.notifier.postEveningWrap(wrap.lines())) briefs.lastWrapDay = digest.dayOf(now)
}

/** Sets company news on a holding beside the reason the reader wrote for owning it. */
internal suspend fun checkTheses(container: AppContainer) {
    val holdings = container.holdingsRepository.holdings.value.filter { it.reasonText != null }
    val preferences = container.alertPreferences
    val settings = preferences.settings()
    val now = System.currentTimeMillis()
    val held = holdings.mapTo(HashSet()) { it.symbol }
    val noted = container.researchNoteRepository.all().filter { it.hasText && it.symbol !in held }.associate { n ->
        n.symbol to listOfNotNull(
            n.why.takeIf { it.isNotBlank() }?.let { "Why it interests you: $it" },
            n.exitIf.takeIf { it.isNotBlank() }?.let { "What would prove you wrong: $it" },
        ).joinToString("\n")
    }
    if (holdings.isEmpty() && noted.isEmpty() || !settings.enabled || preferences.armedAt == 0L || NotificationPolicy.isQuiet(now, settings)) return
    val repository = container.repository
    val mutes = repository.muteRulesNow()
    val stories = repository.alertCandidates(publishedSince = now - DAY_MS, fetchedAfter = preferences.armedAt)
        .filterNot { MuteRules.isMuted(it.sourceName, it.title, it.symbols, mutes) }
    val day = com.abhinavxt.newsforge.core.scan.ScanDigest.dayOf(now)
    val nudges = com.abhinavxt.newsforge.core.research.ThesisCheck.nudges(holdings, stories, day, repository.alreadyNotified(now - STORY_DEDUPE_WINDOW_MS), noted)
    repository.markNotified(nudges.filter { container.notifier.postThesis(it) }.map { it.key })
}

/** After the close: which followed or held stocks a watched strategy now wants in, or out of. Each is traded on paper. */
internal suspend fun checkStrategies(container: AppContainer) {
    val strategies = container.strategyRepository
    val now = System.currentTimeMillis()
    val digest = com.abhinavxt.newsforge.core.scan.ScanDigest
    if (strategies.watched.value.isEmpty() || !digest.isDue(com.abhinavxt.newsforge.core.scan.ScanDigest.Kind.CLOSE, now, strategies.lastDay)) return
    val today = digest.dayOf(now)
    val symbols = container.holdingsRepository.symbols() + container.repository.watchlistSymbols().keys
    // Only stocks whose bar for today has arrived; the rest are looked at on the next run that has them.
    val series = symbols.associateWith { container.candleRepository.dailyBars(it, upToLastClose = true) }
        .filterValues { bars -> bars.lastOrNull()?.let { digest.dayOf(it.openTimeMillis) } == today }
    if (series.isEmpty()) return
    val flips = strategies.flips(series)
    if (flips.isNotEmpty()) container.strategyPaperRepository.applyFlips(flips, now)
    log(container, flips.map { DeskNotice("flip#$today#${it.line}", DeskTag.STRATEGY, null, it.line, listOf(it.symbol)) })
    if (flips.isNotEmpty() && container.alertPreferences.settings().enabled) container.notifier.postScanDigest(com.abhinavxt.newsforge.core.notify.AlertType.FLIPS, "${flips.size} strategy ${if (flips.size == 1) "flip" else "flips"} today", flips.map { it.line }, morning = false, id = com.abhinavxt.newsforge.notify.Notifier.FLIPS_ID)
    strategies.lastDay = today
}

/** One implied-volatility reading after each close, for the indices and the reader's own F&O stocks. */
internal suspend fun recordIv(container: AppContainer) {
    val iv = container.ivRepository
    val now = System.currentTimeMillis()
    val day = com.abhinavxt.newsforge.core.scan.ScanDigest.dayOf(now)
    if (iv.lastDay == day || com.abhinavxt.newsforge.core.rank.MarketClock.phase(now) != com.abhinavxt.newsforge.core.rank.MarketPhase.POST_CLOSE) return
    val market = container.marketDataRepository
    market.refreshDerivatives()
    val own = container.holdingsRepository.symbols() + container.repository.watchlistSymbols().keys
    val stocks = own.filter { it in market.derivatives().value.futures }.take(MAX_IV_STOCKS)
    var answered = false
    for (symbol in listOf("NIFTY", "BANKNIFTY") + stocks) {
        if (iv.refresh(symbol).lastOrNull()?.date?.toEpochDay() == day) answered = true
    }
    if (answered) iv.lastDay = day
}

/** Each stock is two or three requests. */
private const val MAX_IV_STOCKS = 10
private const val DAY_MS = 24L * 60 * 60 * 1000

/** The rules a digest reports: the reader's choice, else the presets, plus their own pipes. */
internal fun digestRules(settings: com.abhinavxt.newsforge.data.ScanSettings): List<com.abhinavxt.newsforge.core.scan.ScanRule> {
    val all = settings.custom + com.abhinavxt.newsforge.core.scan.ScanRule.BUILT_IN + com.abhinavxt.newsforge.core.scan.ScanRule.MOVES
    val chosen = if (settings.digestRules.isEmpty()) {
        com.abhinavxt.newsforge.core.scan.ScanRule.PRESETS
    } else {
        all.filter { it.id in settings.digestRules }
    }
    return (settings.custom + chosen).distinctBy { it.id }
}

/** A bar older than this is a series that stopped updating, not today's signal. */
internal const val FRESH_BAR_MS: Long = 5L * 24 * 60 * 60 * 1000

/**
 * Rings for traps and reversals the board flags on names you follow.
 *
 * Followed means the watchlist, which the broker's positions keep in step with
 * what is held — so a holding is covered without a second list.
 */
private suspend fun announceBoard(container: AppContainer, board: BoardSnapshot) {
    val settings = container.alertPreferences.settings()
    val now = System.currentTimeMillis()
    val repository = container.repository
    val followed = repository.watchlistSymbols().keys
    // Every flag goes in the log, quiet or muted; only the few below ring.
    log(container, BoardAlerts.select(board, followed, emptySet(), now, quiet = false, enabled = true, max = Int.MAX_VALUE).map {
        DeskNotice(it.key, DeskTag.BOARD, it.title, "${it.row.side.label} · score ${it.row.score}", listOf(it.symbol))
    })
    val mutes = repository.muteRulesNow()
    val levels = repository.alertLevelsNow()
    val chosen = BoardAlerts.select(
        board = board,
        followed = followed.filterTo(HashSet()) { LiveAlertGate.hears(it, "", mutes, levels) },
        alreadyNotified = repository.alreadyNotified(now - STORY_DEDUPE_WINDOW_MS),
        nowMillis = now,
        quiet = NotificationPolicy.isQuiet(now, settings),
        enabled = settings.enabled,
    ).filter { LiveAlertGate.hears(it.symbol, it.title, mutes, levels) }
    if (chosen.isEmpty()) return
    val symbols = chosen.map { it.symbol }.distinct()
    val headlines = repository.stories(symbols).first()
        .sortedByDescending { it.article.publishedAt }
        .flatMap { scored -> scored.article.symbols.filter { it in symbols }.map { it to scored.article.title } }
        .distinctBy { it.first }
        .toMap()
    val posted = container.notifier.postBoard(chosen, headlines)
    if (posted.isNotEmpty()) repository.markNotified(posted.map { it.key })
}

/**
 * Scans the followed F&O names while the session is open and rings for what it finds; the
 * repository limits how often. Without this the trap alerts would fire only while someone had
 * the Board screen open.
 */
internal suspend fun scanFollowedBoard(container: AppContainer) {
    if (!container.kiteRepository.checkLogin()) return
    if (MarketClock.phase(System.currentTimeMillis()) != MarketPhase.OPEN) return
    val followed = container.repository.watchlistSymbols().keys
    if (followed.isEmpty()) return
    val board = tolerate(TAG_DESK, "board scan") { container.boardRepository.scanFollowed(followed) } ?: return
    tolerate(TAG_DESK, "board alerts") { announceBoard(container, board) }
}

private const val TAG_DESK = "Desk"

/** Once on a trading morning, while the day's Zerodha login is missing. */
internal fun remindZerodhaLogin(container: AppContainer) {
    val preferences = container.alertPreferences
    val kite = container.kiteRepository
    val now = System.currentTimeMillis()
    val due = LoginPrompt.reminderDue(kite.hasKeys, kite.checkLogin(), preferences.loginReminder, preferences.settings(), preferences.loginRemindedDay, now)
    if (due && container.notifier.postLoginReminder()) preferences.loginRemindedDay = LoginPrompt.day(now)
}

/**
 * Refreshes exchange prices for the names currently in the news.
 *
 * After the news refresh rather than before it, unlike the positions: tiers change who
 * gets alerted and must be current first, but a price changes nothing about what is
 * stored or notified — it is read off the screen. Fetching it before the articles that
 * name the symbols would just price the previous cycle's feed.
 */
internal suspend fun syncQuotes(container: AppContainer) {
    val wanted = tolerate(TAG_QUOTES, "symbol scan") {
        // Price-alert names too, which may be in no story at all: an alert on a quiet
        // company is still an alert, and the exchange response is filtered to `wanted`.
        container.repository.pricedSymbols() +
            container.priceAlertRepository.armed().map { it.symbol } +
            container.indicatorAlertRepository.armedSymbols() +
            container.paperRepository.openSymbols() + container.scanPaperRepository.openSymbols() + container.strategyPaperRepository.openSymbols() +
            container.tradingPreferences.openSymbols()
    } ?: return
    quotePass(
        QuoteSteps(
            exchange = { tolerate(TAG_QUOTES, "exchange quotes") { container.quoteRepository.refresh(wanted) } },
            live = { tolerate(TAG_QUOTES, "live quotes") { syncLiveQuotes(container) } },
            priceAlerts = { tolerate(TAG_QUOTES, "price alerts") { checkPriceAlerts(container) } },
            indicatorAlerts = { tolerate(TAG_QUOTES, "indicator alerts") { checkIndicatorAlerts(container) } },
            paper = { tolerate(TAG_QUOTES, "paper trades") { checkPaperTrades(container) } },
        ),
    )
}

/** Fills paper orders and closes trades whose stop or target has traded, and says so. */
internal suspend fun checkPaperTrades(container: AppContainer) {
    val repo = container.paperRepository
    val scans = container.scanPaperRepository
    val strategies = container.strategyPaperRepository
    if (listOf(repo, scans, strategies).all { it.openSymbols().isEmpty() }) return
    val quotes = container.quoteRepository.quotes().value
    val (shares, unasked) = shareChanges(container, listOf(repo, scans, strategies), quotes)
    val inBe = container.tradeToTrade(listOf(repo, scans, strategies).flatMapTo(HashSet()) { it.openSymbols() })
    // Silent: the scans' and strategies' own trades are a record to read later, not something to act on.
    scans.advance(quotes, System.currentTimeMillis(), shares, unasked, inBe)
    strategies.advance(quotes, System.currentTimeMillis(), shares, unasked, inBe)
    for (t in repo.advance(quotes, System.currentTimeMillis(), shares, unasked, inBe)) {
        if (t.open) {
            container.notifier.postSetup(
                type = com.abhinavxt.newsforge.core.notify.AlertType.PAPER,
                key = "paper#${t.id}",
                symbol = t.symbol,
                title = "Paper: ${t.symbol} order filled at ${com.abhinavxt.newsforge.core.quote.PriceAlerts.rupees(t.entry)}",
                detail = "${if (t.long) "Long" else "Short"} ${t.quantity} shares",
            )
            continue
        }
        if (t.pending) {
            container.notifier.postSetup(type = com.abhinavxt.newsforge.core.notify.AlertType.PAPER, key = "paper#${t.id}", symbol = t.symbol, title = "Paper: ${t.symbol} order cancelled", detail = t.exitReason.orEmpty())
            continue
        }
        val pnl = t.realised ?: 0.0
        container.notifier.postSetup(
            type = com.abhinavxt.newsforge.core.notify.AlertType.PAPER,
            key = "paper#${t.id}",
            symbol = t.symbol,
            title = "Paper: ${t.symbol} ${t.exitReason?.lowercase() ?: "exit"} at ${com.abhinavxt.newsforge.core.quote.PriceAlerts.rupees(t.exit ?: 0.0)}",
            detail = "${if (t.long) "Long" else "Short"} ${t.quantity} from ${com.abhinavxt.newsforge.core.quote.PriceAlerts.rupees(t.entry)} · " +
                "${com.abhinavxt.newsforge.core.plan.PaperBook.rupees(pnl)}" + (t.rMultiple?.let { String.format(java.util.Locale.US, " (%+.1fR)", it) } ?: ""),
        )
    }
}

/**
 * Splits and bonuses for the open trades that have reached a new session, a few stocks a pass:
 * see [com.abhinavxt.newsforge.core.plan.PaperBook.readShares]. A stock left out is asked later.
 * Also returns the stocks with a waiting order that have not been asked yet.
 */
private suspend fun shareChanges(
    container: AppContainer,
    books: List<com.abhinavxt.newsforge.data.PaperRepository>,
    quotes: Map<String, com.abhinavxt.newsforge.core.desk.DeskPayload>,
): Pair<Map<String, List<Pair<java.time.LocalDate, Double>>>, Set<String>> {
    val waiting = books.flatMap { it.book.value.second }.filter { it.open && it.pending && it.limit == null }.mapTo(HashSet()) { it.symbol }
    val due = HashMap<String, Long>()
    val gapped = HashSet<String>()
    for (book in books) {
        val trades = book.book.value.second
        for ((symbol, since) in com.abhinavxt.newsforge.core.plan.PaperBook.sharesDue(trades, quotes)) {
            due[symbol] = minOf(since, due[symbol] ?: since)
        }
        trades.filter { t -> t.open && quotes[t.symbol]?.let { com.abhinavxt.newsforge.core.plan.PaperBook.gapped(t, it) } == true }.forEach { gapped += it.symbol }
    }
    val now = System.currentTimeMillis()
    val read = com.abhinavxt.newsforge.core.plan.PaperBook.readShares(due.keys, gapped, shareAskedAt, shareFailedAt, now, waiting) { symbol ->
        tolerate(TAG_QUOTES, "share events for $symbol") {
            container.marketExtrasRepository.shareEvents(symbol, java.time.LocalDate.ofEpochDay(due.getValue(symbol) + 1))
        }?.factors
    }
    return read to com.abhinavxt.newsforge.core.plan.PaperBook.unasked(waiting, read.keys, shareFailedAt, System.currentTimeMillis())
}

private val shareAskedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
private val shareFailedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

/**
 * Indicator alerts against daily bars with the live price folded in as today's bar, or
 * against finished intraday bars for the alerts that ask for them.
 *
 * Each fires when its formula turns true, so a level that holds all afternoon rings once.
 * The store is updated before posting, and merged by id, so a check racing the screen
 * cannot resurrect a deleted alert.
 */
internal suspend fun checkIndicatorAlerts(container: AppContainer) {
    // Nothing is marked fired while Alerts is off, so it can still ring once it is back on.
    if (!container.alertPreferences.enabled) return
    val repo = container.indicatorAlertRepository
    val (next, hits) = judgeIndicatorAlerts(
        armed = { repo.alerts.value.filter { it.armed } },
        quotes = { container.quoteRepository.quotes().value },
        daily = { symbol -> tolerate(TAG_QUOTES, "bars for $symbol") { container.candleRepository.dailyBars(symbol, 300, upToLastClose = true) }.orEmpty() },
        intraday = { need -> intradayBars(container, need) },
        rebasePending = { container.candleRepository.rebasePending() },
        events = { container.priceEventsNow()?.let { it::between } },
    ) ?: return
    // Asked again: the switch can go off while the bars are fetched.
    if (!container.alertPreferences.enabled) return
    repo.applyCheck(next)
    // Posted before the log, which can be cut off: the store above already says it fired.
    container.notifier.postIndicatorAlerts(hits)
    log(container, hits.map {
        DeskNotice(
            "indicator#${it.alert.id}#${it.alert.lastFiredMillis}", DeskTag.INDICATOR,
            com.abhinavxt.newsforge.core.scan.IndicatorAlerts.headline(it), com.abhinavxt.newsforge.core.scan.IndicatorAlerts.detail(it),
            listOf(it.alert.symbol),
        )
    })
}

internal data class BarNeed(val symbol: String, val interval: com.abhinavxt.newsforge.core.quote.CandleInterval)

/**
 * The indicator check after its bars: those the [armed] alerts need are fetched within [limitMillis], and the alerts
 * read again only then, once [rebasePending] has worked out again what each was last judged on any history the
 * fetch repaired, so that a repair cannot ring one. Returns the alerts as they should be stored and the ones that
 * fired; null when none is armed.
 */
internal suspend fun judgeIndicatorAlerts(
    armed: () -> List<com.abhinavxt.newsforge.core.scan.IndicatorAlert>,
    quotes: () -> Map<String, com.abhinavxt.newsforge.core.desk.DeskPayload>,
    daily: suspend (String) -> List<com.abhinavxt.newsforge.core.quote.Candle>,
    intraday: suspend (BarNeed) -> List<com.abhinavxt.newsforge.core.quote.Candle>,
    rebasePending: suspend () -> Unit,
    events: suspend () -> com.abhinavxt.newsforge.core.scan.EventLookup?,
    now: () -> Long = System::currentTimeMillis,
    limitMillis: Long = TickBudget.ALERT_BARS_MS,
    triedAt: MutableMap<BarNeed, Long> = barTriedAt,
): Pair<List<com.abhinavxt.newsforge.core.scan.IndicatorAlert>, List<com.abhinavxt.newsforge.core.scan.IndicatorAlertHit>>? {
    if (armed().isEmpty()) return null
    val quoted = quotes()
    val alerting = com.abhinavxt.newsforge.core.scan.IndicatorAlerts
    fun needs(alert: com.abhinavxt.newsforge.core.scan.IndicatorAlert): List<BarNeed> = when {
        alert.frame != com.abhinavxt.newsforge.core.ta.Timeframe.DAY -> listOf(BarNeed(alert.symbol, alert.frame.source))
        else -> listOfNotNull(
            BarNeed(alert.symbol, com.abhinavxt.newsforge.core.quote.CandleInterval.DAY),
            BarNeed(alert.symbol, com.abhinavxt.newsforge.core.quote.CandleInterval.FIVE_MINUTE).takeIf { alerting.needsAgreement(alert.formula) },
        )
    }
    val (alerts, got) = readAfter(armed) { asked ->
        fetchWithin(limitMillis, asked.flatMap(::needs).distinct(), triedAt) { need ->
            if (need.interval == com.abhinavxt.newsforge.core.quote.CandleInterval.DAY) daily(need.symbol) else intraday(need)
        }.also { rebasePending() }
    }
    // One whose bars did not all arrive is left for the next tick, never judged on part of them.
    val ready = alerts.filter { alert -> needs(alert).all { it in got } }
    fun bars(interval: com.abhinavxt.newsforge.core.quote.CandleInterval) = got.filterKeys { it.interval == interval }.mapKeys { it.key.symbol }
    return alerting.check(
        ready, bars(com.abhinavxt.newsforge.core.quote.CandleInterval.DAY), quoted, now(),
        bars(com.abhinavxt.newsforge.core.quote.CandleInterval.FIVE_MINUTE), bars(com.abhinavxt.newsforge.core.quote.CandleInterval.MINUTE),
        if (ready.isEmpty()) null else events(),
    )
}

private val barTriedAt = java.util.concurrent.ConcurrentHashMap<BarNeed, Long>()

/**
 * The stored intraday bars for [need], topped up once per bar while there are new ones.
 *
 * Asked for [BAR_LAG_MS] into each five-minute bar, when the one before it has settled; the answer is
 * stored before this returns.
 */
private suspend fun intradayBars(container: AppContainer, need: BarNeed): List<com.abhinavxt.newsforge.core.quote.Candle> {
    val candles = container.candleRepository
    val (symbol, interval) = need
    val now = System.currentTimeMillis()
    val slot = if (interval == com.abhinavxt.newsforge.core.quote.CandleInterval.MINUTE) now / MINUTE_MS else (now - BAR_LAG_MS) / RANGE_CHECK_GAP_MS
    val trading = com.abhinavxt.newsforge.core.rank.MarketClock.phase(now) == com.abhinavxt.newsforge.core.rank.MarketPhase.OPEN ||
        now - com.abhinavxt.newsforge.core.rank.MarketClock.lastCloseMillis(now) < AFTER_CLOSE_MS
    return tolerate(TAG_QUOTES, "${interval.wireName} bars for $symbol") {
        suspend fun stored() = candles.series(symbol, interval, candles.keepMillis(interval)).first()
        if (trading && slot != barSlots[need]) {
            // Asked for every minute, so once there is a history only the newest few are sent for.
            if (interval == com.abhinavxt.newsforge.core.quote.CandleInterval.MINUTE && stored().size >= 60) candles.request(symbol, interval, 10)
            else candles.request(symbol, interval)
            // Only once it has answered: a request cut off is made again, not read as done.
            barSlots[need] = slot
        }
        stored()
    }.orEmpty()
}

/**
 * Full quotes — VWAP, volume — for alert and followed names, during the session.
 *
 * Signed in to Zerodha, one batch request prices them live; whatever it does not answer, or
 * all of them when signed out, comes from the exchange's quote page. Alert names first, since
 * a VWAP or volume alert cannot fire on the index list's quote.
 */
internal suspend fun syncLiveQuotes(container: AppContainer) {
    val now = System.currentTimeMillis()
    if (com.abhinavxt.newsforge.core.rank.MarketClock.phase(now) != com.abhinavxt.newsforge.core.rank.MarketPhase.OPEN) return
    val alerting = container.priceAlertRepository.armed().map { it.symbol } +
        container.indicatorAlertRepository.armedSymbols() + container.paperRepository.openSymbols() + container.scanPaperRepository.openSymbols() + container.strategyPaperRepository.openSymbols() +
        container.tradingPreferences.openSymbols()
    val wanted = (alerting + container.repository.watchlistSymbols().keys).map { it.uppercase() }.distinct()
    askLiveQuotes(container, wanted)
}

/**
 * Fires price alerts against the freshest quotes on hand, the same ones every screen shows.
 * Each one is disarmed before it is posted, and only posted if this caller is the one that
 * disarmed it — the live watch and the periodic sync can both be running, and one cross
 * should be one buzz.
 */
internal suspend fun checkPriceAlerts(container: AppContainer) {
    // Left armed while Alerts is off: a level the reader set is not used up unheard.
    if (!container.alertPreferences.enabled) return
    val alerts = container.priceAlertRepository
    val rules = alerts.armed()
    if (rules.isEmpty()) return
    val quotes = container.quoteRepository.quotes().value
    val now = System.currentTimeMillis()
    val fired = PriceAlerts.check(rules, quotes, now)
    if (fired.isEmpty()) return
    val events = container.priceEventsNow()
    // Each is marked as it rings, after the slow part, so a job stopped meanwhile leaves it armed.
    ringEach(
        fired,
        // Asked again: the switch can go off while the context is fetched.
        on = { container.alertPreferences.enabled },
        describe = { hit ->
            // RSI, MACD and the averages beside the price, so the buzz says what kind of move it is.
            val bars = tolerate(TAG_QUOTES, "alert context") { container.candleRepository.dailyBars(hit.rule.symbol, 300) }.orEmpty()
            val live = com.abhinavxt.newsforge.core.scan.IndicatorAlerts.withLive(bars, quotes[hit.rule.symbol], now)
            val exDate = com.abhinavxt.newsforge.core.scan.EventGaps.exDateNote(hit.rule.symbol, java.time.Instant.ofEpochMilli(now).atZone(MarketClock.ZONE).toLocalDate(), events?.let { it::between })
            hit.copy(context = listOfNotNull(com.abhinavxt.newsforge.core.scan.IndicatorAlerts.context(live).ifEmpty { null }, exDate).joinToString("\n").ifEmpty { null })
        },
    ) { hit ->
        if (alerts.markTriggered(hit.rule.id, hit.price)) {
            container.notifier.postPriceAlerts(listOf(hit))
            log(container, listOf(DeskNotice("price#${hit.rule.id}#$now", DeskTag.PRICE, PriceAlerts.headline(hit), PriceAlerts.detail(hit), listOf(hit.rule.symbol))))
        }
    }
}

private const val TAG_QUOTES = "QuoteSync"

/**
 * Notifies about recent stories, whichever refresh stored them.
 *
 * Shared by the periodic sync and the live watch. Candidates come from the store rather
 * than from a refresh's report, so a story the open feed or the other worker fetched first
 * is still judged — see [com.abhinavxt.newsforge.data.NewsRepository.alertCandidates].
 *
 * Here rather than in the repository because notifications are a delivery concern: a
 * repository that posted them could not be exercised without a NotificationManager.
 */
internal suspend fun postStoryAlerts(container: AppContainer) {
    val preferences = container.alertPreferences
    val settings = preferences.settings()
    if (!settings.enabled) return

    val now = System.currentTimeMillis()
    val armedAt = preferences.armedAt
    if (armedAt == 0L) {
        // The first look only sets the line. Everything already stored predates it, and
        // a fresh install's first sync is hundreds of unread stories at once.
        preferences.armedAt = now
        return
    }
    // Checked before reading anything, and without moving the line: what lands overnight
    // is still a candidate at 06:30, within the age limit.
    if (NotificationPolicy.isQuiet(now, settings)) return

    val repository = container.repository
    val mutes = repository.muteRulesNow()
    // First, so the night's best stories arrive as one summary rather than each ringing
    // on its own in the minutes after quiet hours end.
    postQuietDigest(container, settings, now, armedAt, mutes)
    val candidates = repository.alertCandidates(
        publishedSince = now - settings.maxAgeMinutes * 60_000,
        fetchedAfter = armedAt,
    ).filterNot { MuteRules.isMuted(it.sourceName, it.title, it.symbols, mutes) }
    if (candidates.isEmpty()) return

    val alerts = NotificationPolicy.select(
        candidates = candidates,
        watchlist = repository.watchlistSymbols(),
        alreadyNotified = repository.alreadyNotified(now - STORY_DEDUPE_WINDOW_MS),
        weights = repository.positionWeights(),
        levels = repository.alertLevelsNow(),
        settings = settings,
        nowMillis = now,
        firstRun = false,
    )
    if (alerts.isEmpty()) return

    // Marked after posting, and only for what posted. A refusal mid-batch then leaves the
    // rest unmarked, so the next pass tries them again rather than recording as
    // delivered a story nobody was ever shown.
    val posted = container.notifier.post(alerts)
    if (posted.isEmpty()) return
    repository.markNotified(posted.flatMap { NotificationPolicy.notifiedKeys(it, now) })
}

internal suspend fun ringWordAlerts(container: AppContainer) {
    val words = container.wordAlertRepository
    if (words.matches.value.isEmpty()) return
    val repository = container.repository
    ringWordAlerts(
        words = words,
        settings = container.alertPreferences.settings(),
        now = System.currentTimeMillis(),
        rung = { repository.alreadyNotified(it) },
        hears = {
            val mutes = repository.muteRulesNow()
            val levels = repository.alertLevelsNow()
            val heard: (WordMatch) -> Boolean = { LiveAlertGate.hears(it.symbol, "${it.symbol}: ${it.subject}", mutes, levels) }
            heard
        },
        post = container.notifier::postWords,
        mark = repository::markNotified,
        armedAt = container.alertPreferences.armedAt,
    )
}

/** One notification for the filings not yet rung. With Alerts off or in quiet hours they wait. */
internal suspend fun ringWordAlerts(
    words: WordAlertRepository,
    settings: AlertSettings,
    now: Long,
    rung: suspend (since: Long) -> Set<String>,
    hears: suspend () -> (WordMatch) -> Boolean,
    post: (List<WordMatch>) -> Boolean,
    mark: suspend (List<String>) -> Unit,
    armedAt: Long = 0,
) {
    if (!LiveAlertGate.open(settings, now)) return
    words.ringTurn.withLock {
        val pending = WordAlerts.pending(words.matches.value, words.alerts.value, rung(Retention.notifiedCutoffMillis(now)), now, armedAt)
        if (pending.isEmpty()) return
        val (heard, muted) = pending.partition(hears())
        // A muted stock's is marked as rung, so that lifting the mute does not ring what is old.
        if (muted.isNotEmpty()) mark(muted.map(WordAlerts::key))
        if (heard.isNotEmpty() && post(heard)) mark(heard.map(WordAlerts::key))
    }
}

/**
 * One notification, once per night, with what quiet hours held back.
 *
 * Quiet hours used to drop the night's alerts outright — the age limit had expired them
 * by morning — so a regulator acting at 23:00 on a holding was never mentioned at all.
 * Everything summarised is marked notified, so none of it rings again on its own.
 */
private suspend fun postQuietDigest(
    container: AppContainer,
    settings: AlertSettings,
    now: Long,
    armedAt: Long,
    mutes: List<MuteRule>,
) {
    val preferences = container.alertPreferences
    if (!preferences.digestEnabled) return
    val end = NotificationPolicy.lastQuietEnd(now, settings) ?: return
    if (preferences.lastDigestFor >= end) return
    // Recorded before posting: a digest that fails to post is not worth retrying all
    // morning, and one that posts twice is worse than one that never did.
    preferences.lastDigestFor = end

    val repository = container.repository
    val start = NotificationPolicy.quietStart(end, settings)
    val held = repository.alertCandidates(publishedSince = start, fetchedAfter = armedAt)
        .filter { it.publishedAt in start until end }
        .filterNot { MuteRules.isMuted(it.sourceName, it.title, it.symbols, mutes) }
    if (held.isEmpty()) return

    val chosen = NotificationPolicy.digest(
        candidates = held,
        watchlist = repository.watchlistSymbols(),
        alreadyNotified = repository.alreadyNotified(now - STORY_DEDUPE_WINDOW_MS),
        settings = settings,
        nowMillis = now,
        weights = repository.positionWeights(),
        levels = repository.alertLevelsNow(),
    )
    if (chosen.isEmpty()) return
    if (container.notifier.postDigest(chosen)) {
        repository.markNotified(chosen.flatMap { NotificationPolicy.notifiedKeys(it, now) })
    }
}

/**
 * News that reaches a followed company through what it buys or who it deals with: a material
 * moving more than it usually does, or a partner winning, buying, reporting or in trouble.
 */
internal suspend fun checkLinks(container: AppContainer) {
    val preferences = container.alertPreferences
    val settings = preferences.settings()
    val now = System.currentTimeMillis()
    if (!settings.enabled || !preferences.linkAlerts || preferences.armedAt == 0L || NotificationPolicy.isQuiet(now, settings)) return
    val repository = container.repository
    val followed = repository.watchlistSymbols().keys + container.holdingsRepository.symbols()
    if (followed.isEmpty()) return
    val store = container.linkRepository
    store.refreshOldest(followed)
    val links = store.links().filter { it.symbol in followed }
    val notified = repository.alreadyNotified(now - LINK_DEDUPE_MS)

    val today = com.abhinavxt.newsforge.core.scan.ScanDigest.dayOf(now)
    if (links.isNotEmpty() && store.lastMaterialDay != today) {
        store.lastMaterialDay = today
        for (move in store.materialMoves(links)) {
            val key = "material#${move.material.name}#${move.percent > 0}"
            if (key in notified) continue
            val (title, detail, symbol) = com.abhinavxt.newsforge.core.links.LinkAlerts.material(move, links) ?: continue
            if (container.notifier.postSetup(com.abhinavxt.newsforge.core.notify.AlertType.LINK, key, symbol, title, detail)) repository.markNotified(listOf(key))
        }
    }

    val mutes = repository.muteRulesNow()
    val stories = repository.alertCandidates(publishedSince = now - settings.maxAgeMinutes * 60_000, fetchedAfter = preferences.armedAt)
        // One that names a followed company is judged as that company's own news.
        .filter { it.category in com.abhinavxt.newsforge.core.links.LinkAlerts.PARTNER_NEWS && it.symbols.none { s -> s in followed } }
        .filterNot { MuteRules.isMuted(it.sourceName, it.title, it.symbols, mutes) }
        .distinctBy { it.clusterId }
    var budget = MAX_LINK_STORIES
    for (story in stories) {
        if (budget == 0) break
        val key = "partner#${story.clusterId}"
        if (key in notified) continue
        val partner = story.symbols.firstOrNull() ?: continue
        val why = com.abhinavxt.newsforge.core.links.LinkAlerts.partner(partner, links) ?: continue
        if (container.notifier.postSetup(com.abhinavxt.newsforge.core.notify.AlertType.LINK, key, partner, story.title, why)) {
            repository.markNotified(listOf(key))
            budget--
        }
    }
}

private const val LINK_DEDUPE_MS = 7L * 24 * 60 * 60 * 1000
private const val MAX_LINK_STORIES = 2

/** How far back to look for an existing alert on the same story. */
private const val STORY_DEDUPE_WINDOW_MS = 48L * 60 * 60 * 1000

/**
 * The pre-open read and its one notification: the followed names gapping hardest.
 *
 * Fetched from 09:08, when the auction has matched, until the bell; the notification goes
 * once a day and only for followed names, since the whole-market list lives in Today.
 */
internal suspend fun checkPreOpen(container: AppContainer) {
    val now = System.currentTimeMillis()
    val time = java.time.Instant.ofEpochMilli(now).atZone(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE)
    val minutes = time.hour * 60 + time.minute
    if (!MarketClock.isTradingDay(time.toLocalDate()) || minutes < 9 * 60 + 8 || minutes > 9 * 60 + 30) return
    val snapshot = container.marketDataRepository.refreshPreOpen() ?: return
    val trading = container.tradingPreferences
    val day = time.toLocalDate().toEpochDay()
    if (!trading.current().preOpenAlert || trading.lastPreOpenDay == day) return
    val followed = container.repository.watchlistSymbols().keys
    val lines = snapshot.gappers(minPercent = 1.0, max = 200)
        .filter { it.symbol in followed }
        .take(6)
        .map { it.symbol to String.format(java.util.Locale.US, "%s %+.1f%% · ₹%,.2f", it.symbol, it.gapPercent, it.price) }
    val open = LiveAlertGate.open(container.alertPreferences.settings(), now)
    val mutes = container.repository.muteRulesNow()
    val levels = container.repository.alertLevelsNow()
    val ring = lines.filter { (symbol, line) -> LiveAlertGate.hears(symbol, line, mutes, levels) }.map { it.second }
    if (lines.isNotEmpty()) log(container, listOf(DeskNotice("preopen#$day", DeskTag.PRE_OPEN, "Pre-open gaps in your list", lines.joinToString("\n") { it.second }, lines.map { it.first })))
    // Held back by the switch or quiet hours, the day stays unmarked for a later run in the window.
    if (lines.isEmpty() || (open && (ring.isEmpty() || container.notifier.postScanDigest(com.abhinavxt.newsforge.core.notify.AlertType.PREOPEN, "Pre-open gaps in your list", ring, morning = true)))) {
        trading.lastPreOpenDay = day
    }
}

/**
 * During the session: opening-range breaks on followed names, and scans they just entered.
 *
 * Both once per symbol and day (per rule, for scans), through the notified table, and at
 * most [MAX_LIVE_ALERTS] a pass so a broad rally cannot bury the phone. Scans run at most
 * every [LIVE_SCAN_GAP_MS]: daily rules on a live bar do not change minute to minute.
 * Every hit announced is also paper-tracked, which is what the Scans screen's live record
 * is built from.
 */
internal suspend fun postLiveSetups(container: AppContainer) {
    val now = System.currentTimeMillis()
    if (com.abhinavxt.newsforge.core.rank.MarketClock.phase(now) != com.abhinavxt.newsforge.core.rank.MarketPhase.OPEN) return
    // Before the announced keys are read: an edit cut short must not keep the new conditions quiet.
    container.finishScanEdits()
    val trading = container.tradingPreferences
    val settings = trading.current()
    val followed = container.repository.watchlistSymbols().keys
    if (followed.isEmpty()) return
    val day = java.time.Instant.ofEpochMilli(now).atZone(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE).toLocalDate()
    val since = day.atStartOfDay(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE).toInstant().toEpochMilli()
    // The keys carry their day; the week is for what rang in the session before.
    val notified = container.repository.alreadyNotified(since - LINK_DEDUPE_MS)
    val open = LiveAlertGate.open(container.alertPreferences.settings(), now)
    val mutes = container.repository.muteRulesNow()
    val levels = container.repository.alertLevelsNow()
    var budget = MAX_LIVE_ALERTS

    // Once per five-minute bar, not per one-minute tick: each check fetches bars.
    if (settings.rangeBreakAlerts && now - lastRangeCheckAt >= RANGE_CHECK_GAP_MS) {
        lastRangeCheckAt = now
        for (symbol in followed.take(LIVE_SYMBOLS)) {
            if (budget == 0) break
            container.candleRepository.request(symbol, com.abhinavxt.newsforge.core.quote.CandleInterval.FIVE_MINUTE)
            val bars = container.candleRepository.series(symbol, com.abhinavxt.newsforge.core.quote.CandleInterval.FIVE_MINUTE).first()
            val today = com.abhinavxt.newsforge.core.scan.Intraday.session(bars, day)
            val hit = com.abhinavxt.newsforge.core.scan.Intraday.rangeBreak(symbol, today, now) ?: continue
            val key = com.abhinavxt.newsforge.core.scan.Intraday.rangeAlertKey(day, symbol, hit.up)
            // Exchange bars carry no volume, so there was nothing to confirm with; say so.
            val volume = hit.volumeMultiple?.let { String.format(java.util.Locale.US, " on %.1f× volume", it) }
                ?: " (exchange bars: no volume check)"
            val title = "$symbol ${if (hit.up) "broke above" else "broke below"} its opening range"
            val detail = String.format(
                java.util.Locale.US, "5-min close at %s: ₹%,.2f %s the first 15 minutes' %s of ₹%,.2f%s.",
                java.time.Instant.ofEpochMilli(com.abhinavxt.newsforge.core.scan.Intraday.brokeAt(hit))
                    .atZone(MarketClock.ZONE).toLocalTime().toString(),
                hit.price, if (hit.up) "over" else "under", if (hit.up) "high" else "low", hit.level, volume,
            )
            log(container, listOf(DeskNotice(key, DeskTag.SET_UP, title, detail, listOf(symbol))))
            if (open && com.abhinavxt.newsforge.core.scan.Intraday.isFresh(hit, now) && LiveAlertGate.hears(symbol, title, mutes, levels) && key !in notified && container.notifier.postSetup(com.abhinavxt.newsforge.core.notify.AlertType.SETUP, key, symbol, title, detail)) {
                container.repository.markNotified(listOf(key))
                budget--
            }
        }
    }

    if (settings.liveScanAlerts && now - trading.lastLiveScanAt >= LIVE_SCAN_GAP_MS) {
        trading.lastLiveScanAt = now
        val rules = digestRules(container.scanPreferences.current())
        val quotes = container.quoteRepository.quotes().value
        // These scans read only what is stored, and the tick's warm-up comes after them.
        withTimeoutOrNull(TickBudget.FOLLOWED_BARS_MS) { tolerate(TAG_TICK, "followed bars") { container.candleRepository.warm(followed.toList(), mend = false) } }
        val series = container.candleRepository.dailySeries(followed).first()
        val tracked = ArrayList<com.abhinavxt.newsforge.core.scan.TrackedSignal>()
        // Read with today's bar in place, as the scans are.
        val today = series.mapValues { (symbol, daily) -> com.abhinavxt.newsforge.core.scan.Intraday.withLiveBar(daily, quotes[symbol], now) }
        val gaps = com.abhinavxt.newsforge.core.scan.EventGaps.all(today, container.priceEventsNow()?.let { it::between })
        val facts = container.factsRepository.of(rules, today, gaps, live = true, filesMillis = TickBudget.DELIVERY_MS)
        for ((symbol, daily) in series) {
            val live = today.getValue(symbol)
            if (live === daily) continue
            val hits = com.abhinavxt.newsforge.core.scan.ScanEngine.run(symbol, live, rules, newerThanMillis = since, facts = facts[symbol].orEmpty(), gaps = gaps.getValue(symbol))
                .filter { container.scanPreferences.isCurrent(it.rule) && it.streak == 1 && !com.abhinavxt.newsforge.core.scan.Intraday.rangYesterday(symbol, live, it.rule, facts[symbol].orEmpty(), notified) }
            for (hit in hits) {
                tracked += com.abhinavxt.newsforge.core.scan.SignalTracker.fromHit(hit, day)
                val key = com.abhinavxt.newsforge.core.scan.Intraday.scanAlertKey(day, symbol, hit.rule.id)
                val detail = "${hit.rule.description} — at ₹${String.format(java.util.Locale.US, "%,.2f", hit.close)}" +
                    (hit.changePercent?.let { String.format(java.util.Locale.US, ", %+.1f%% today", it) }.orEmpty()) +
                    if (hit.bonusUnchecked) ", ${com.abhinavxt.newsforge.core.scan.EventGaps.UNCHECKED}" else ""
                log(container, listOf(DeskNotice(key, DeskTag.SET_UP, "$symbol: ${hit.rule.name}", detail, listOf(symbol))))
                if (!open || budget == 0 || key in notified || !LiveAlertGate.hears(symbol, "$symbol: ${hit.rule.name}", mutes, levels)) continue
                if (container.notifier.postSetup(com.abhinavxt.newsforge.core.notify.AlertType.SETUP, key, symbol, "$symbol: ${hit.rule.name}", detail)) {
                    markAnnounced(
                        mark = { container.repository.markNotified(listOf(key)) },
                        stillCurrent = { container.scanPreferences.isCurrent(hit.rule) },
                        forget = { container.repository.forgetScanAlerts(hit.rule.id) },
                    )
                    budget--
                }
            }
        }
        val read = rules.associateBy { it.id }
        trading.track(tracked) { container.scanPreferences.isCurrent(read.getValue(it.ruleId)) }
    }
}

/**
 * Notes an alert as sent. An edit while it was being noted has already dropped the old notes,
 * so this one would quiet the new conditions: asked after writing, and dropped again.
 */
internal suspend fun markAnnounced(mark: suspend () -> Unit, stillCurrent: () -> Boolean, forget: suspend () -> Unit) {
    mark()
    if (!stillCurrent()) forget()
}

/** Records the close's scan hits on the whole universe, for the live record. */
internal fun trackDigestHits(container: AppContainer, hits: List<com.abhinavxt.newsforge.core.scan.ScanHit>, nowMillis: Long) {
    val day = java.time.Instant.ofEpochMilli(nowMillis).atZone(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE).toLocalDate()
    val read = hits.associate { it.rule.id to it.rule }
    container.tradingPreferences.track(
        hits.filter { it.fresh }.map { hit ->
            val barDay = java.time.Instant.ofEpochMilli(hit.barMillis)
                .atZone(com.abhinavxt.newsforge.core.rank.MarketClock.ZONE).toLocalDate()
            com.abhinavxt.newsforge.core.scan.SignalTracker.fromHit(hit, if (barDay.isAfter(day)) day else barDay)
        }
    ) { container.scanPreferences.isCurrent(read.getValue(it.ruleId)) }
}

internal const val MAX_LIVE_ALERTS = 3
internal const val LIVE_SYMBOLS = 25
internal const val LIVE_SCAN_GAP_MS = 10L * 60 * 1000
internal const val RANGE_CHECK_GAP_MS = 5L * 60 * 1000

private const val BAR_LAG_MS = 45_000L
private const val MINUTE_MS = 60_000L
private const val AFTER_CLOSE_MS = com.abhinavxt.newsforge.core.rank.MarketClock.SETTLE_MS

@Volatile
private var lastRangeCheckAt = 0L

private val barSlots = java.util.concurrent.ConcurrentHashMap<BarNeed, Long>()
