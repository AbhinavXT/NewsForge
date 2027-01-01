@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.calendar.ResultHeadlines
import com.abhinavxt.newsforge.core.scan.ResultsMeeting
import kotlinx.coroutines.NonCancellable
import android.util.Log
import com.abhinavxt.newsforge.core.backup.FeedBackup
import com.abhinavxt.newsforge.core.backup.FeedMergeResult
import com.abhinavxt.newsforge.core.backup.FeedRecord
import com.abhinavxt.newsforge.core.dedupe.ClusterInput
import com.abhinavxt.newsforge.core.dedupe.ClusterMember
import com.abhinavxt.newsforge.core.dedupe.Clusterer
import com.abhinavxt.newsforge.core.feed.FeedParseException
import com.abhinavxt.newsforge.core.feed.FeedParser
import com.abhinavxt.newsforge.core.dedupe.ClusterFacts
import com.abhinavxt.newsforge.core.feed.NseFilings
import com.abhinavxt.newsforge.core.feed.NseSession
import com.abhinavxt.newsforge.core.learn.ImportanceModel
import com.abhinavxt.newsforge.core.search.SearchQuery
import com.abhinavxt.newsforge.core.model.Category
import com.abhinavxt.newsforge.core.summary.OutletText
import com.abhinavxt.newsforge.core.summary.StoryBrief
import com.abhinavxt.newsforge.core.summary.StoryBriefs
import com.abhinavxt.newsforge.core.model.FeedSource
import com.abhinavxt.newsforge.core.model.SourceTier
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.notify.AlertCandidate
import com.abhinavxt.newsforge.core.notify.AlertNoise
import com.abhinavxt.newsforge.core.desk.PositionSnapshot
import com.abhinavxt.newsforge.core.desk.ScreenResult
import com.abhinavxt.newsforge.core.notify.CompanyAlertLevel
import com.abhinavxt.newsforge.core.notify.WatchSource
import com.abhinavxt.newsforge.core.notify.WatchTier
import com.abhinavxt.newsforge.core.tag.SeedSymbols
import com.abhinavxt.newsforge.core.tag.StoryStocks
import com.abhinavxt.newsforge.core.tag.SymbolLexicon
import com.abhinavxt.newsforge.core.tag.SymbolRenames
import com.abhinavxt.newsforge.core.news.NewsVersion
import com.abhinavxt.newsforge.data.db.VersionRow
import com.abhinavxt.newsforge.data.db.ArticleDao
import com.abhinavxt.newsforge.data.db.ArticleEntity
import com.abhinavxt.newsforge.data.db.ArticleSymbolEntity
import com.abhinavxt.newsforge.data.db.ClusterTextRow
import com.abhinavxt.newsforge.data.db.CoverageRow
import com.abhinavxt.newsforge.core.feed.DefaultFeeds
import com.abhinavxt.newsforge.core.calendar.UpcomingEvent
import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.feed.FeedSeeding
import com.abhinavxt.newsforge.core.mute.MuteKind
import com.abhinavxt.newsforge.core.mute.MuteRule
import com.abhinavxt.newsforge.core.feed.FeedValidation
import com.abhinavxt.newsforge.data.db.CalendarDao
import com.abhinavxt.newsforge.data.db.ScreenResultDao
import com.abhinavxt.newsforge.data.db.ScreenResultEntity
import com.abhinavxt.newsforge.data.db.CalendarEventEntity
import com.abhinavxt.newsforge.data.db.FeedDao
import com.abhinavxt.newsforge.data.db.MuteDao
import com.abhinavxt.newsforge.data.db.MuteRuleEntity
import com.abhinavxt.newsforge.data.db.FeedEntity
import com.abhinavxt.newsforge.data.db.FeedStateDao
import com.abhinavxt.newsforge.data.db.FeedStateEntity
import com.abhinavxt.newsforge.data.db.NotifiedDao
import com.abhinavxt.newsforge.data.db.NotifiedEntity
import com.abhinavxt.newsforge.data.db.StoryRow
import com.abhinavxt.newsforge.data.db.SymbolAlertDao
import com.abhinavxt.newsforge.data.db.SymbolAlertEntity
import com.abhinavxt.newsforge.data.db.WatchlistDao
import com.abhinavxt.newsforge.data.db.WatchlistEntity
import com.abhinavxt.newsforge.data.ingest.FeedRanking
import com.abhinavxt.newsforge.data.ingest.Ingest
import com.abhinavxt.newsforge.data.ingest.Retention
import com.abhinavxt.newsforge.data.model.ArticleSummary
import com.abhinavxt.newsforge.data.model.FeedOutcome
import com.abhinavxt.newsforge.data.model.NewArticle
import com.abhinavxt.newsforge.data.model.ScoredArticle
import com.abhinavxt.newsforge.data.model.WatchlistView
import com.abhinavxt.newsforge.data.model.SyncReport
import com.abhinavxt.newsforge.data.net.BackupJson
import com.abhinavxt.newsforge.data.net.CacheValidators
import com.abhinavxt.newsforge.data.net.FeedFetcher
import com.abhinavxt.newsforge.data.net.FetchResult
import com.abhinavxt.newsforge.data.net.NseJson
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Single source of truth for news.
 *
 * The read side returns ranked stories; the write side is [refresh], which polls every
 * enabled feed and folds new items into the store. Both are driven by the same clock so
 * that tests can pin time.
 */
class NewsRepository(
    private val articleDao: ArticleDao,
    private val feedStateDao: FeedStateDao,
    private val fetcher: FeedFetcher,
    private val feedDao: FeedDao,
    private val watchlistDao: WatchlistDao,
    private val notifiedDao: NotifiedDao,
    private val calendarDao: CalendarDao,
    private val screenDao: ScreenResultDao,
    private val positionRows: PositionRows,
    private val muteDao: MuteDao,
    private val symbolAlertDao: SymbolAlertDao,
    private val feedPreferences: FeedPreferences,
    /**
     * The tagging table, asked for on every refresh rather than held.
     *
     * A function because the table changes underneath a running process: the company
     * list is refreshed just before the news, and a lexicon captured at construction kept
     * tagging with whatever existed when the app started — on a fresh install, the seed
     * list alone — until the process died.
     */
    private val lexicon: () -> SymbolLexicon = { SeedSymbols.LEXICON },
    /**
     * The learned ranking, when there is one.
     *
     * A flow rather than a snapshot so the feed re-orders the moment a sync teaches the
     * model something, rather than on the next database change. Defaults to an
     * untrained model, under which ranking is exactly what it was before learning
     * existed — which is also what every existing test sees.
     */
    private val importance: StateFlow<ImportanceModel> = MutableStateFlow(ImportanceModel()),
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /**
     * Shown each NSE list as it arrived, before the routine filings are dropped and the text is cut, for the
     * reader's words in filings.
     */
    private val filingRows: suspend (FeedKind, List<Map<String, String?>>) -> Unit = { _, _ -> },
    /**
     * Where ranking and row mapping happen.
     *
     * Room confines the query itself, but every operator downstream of it runs wherever
     * the flow is collected — which for a ViewModel is the main thread. Scoring and
     * sorting a week of stories there is a frame budget the feed does not have, so the
     * read side declares its own dispatcher rather than trusting the collector's.
     */
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {

    /** Serialises refreshes; a manual pull during a scheduled sync must not double-insert. */
    private val refreshLock = Mutex()

    /** Last completed refresh. Read and written under [refreshLock] only. */
    private var lastReport: SyncReport? = null

    // ------------------------------------------------------------------ read

    /**
     * Ranked stories from the last [Retention.KEEP_DAYS] days.
     *
     * Scores are recomputed on every emission rather than stored, so the ordering is
     * correct for the moment it is rendered. The flow re-emits on database change, not on
     * the passage of time — the UI refreshes on resume to pick up decay.
     */
    fun stories(symbols: List<String> = emptyList()): Flow<List<ScoredArticle>> =
        // The cutoff is recomputed per tick rather than captured once. This flow is built
        // when the feed's view model is constructed and collected for as long as the app
        // is in front of someone, so a cutoff fixed at construction stops sliding the
        // moment it is taken — leave the feed open overnight and it is still showing the
        // window that closed when it was opened.
        ticks(WINDOW_TICK_MS, clock)
            .flatMapLatest { now ->
                val since = Retention.cutoffMillis(now)
                if (symbols.isEmpty()) {
                    articleDao.stories(since, MARKET_CATEGORIES)
                } else {
                    articleDao.storiesForSymbols(since, symbols)
                }
            }
            .combine(importance) { list, model ->
                FeedRanking.rank(list.map { it.toSummary() }, clock(), model)
            }
            .flowOn(computeDispatcher)

    /**
     * Free-text search, over a wider window than the feed.
     *
     * Reaches back to the history floor rather than the feed's window, because the reason
     * to search is usually to find something remembered but no longer scrollable — and
     * those are exactly the older ones. Past the window most matches are compacted, so
     * they are found by headline, outlet and ticker rather than by summary.
     */
    fun search(text: String): Flow<List<ScoredArticle>> {
        val trimmed = text.trim()
        if (trimmed.length < MIN_SEARCH_CHARS) return flowOf(emptyList())
        val since = Retention.historyCutoffMillis(clock())
        val symbol = trimmed.uppercase()
        val match = SearchQuery.toMatch(trimmed)
        val rows = if (match != null) {
            articleDao.searchText(match = match, symbol = symbol, since = since)
        } else {
            // Nothing searchable once punctuation is stripped — "L&T", "M&M" — but it
            // may still be a ticker, which is the one thing such input is likely to be.
            articleDao.searchSymbol(symbol = symbol, since = since)
        }
        return rows
            .combine(importance) { list, model ->
                // Scored, so the story sheet can still explain each result, but kept in
                // the order the query returned: newest first. A search is asking when
                // something happened, and the feed's importance score decays by the
                // hour — ordering by it would scatter a two-month-old match
                // unpredictably among this morning's.
                FeedRanking.scoreInOrder(list.map { it.toSummary() }, clock(), model)
            }
            .flowOn(computeDispatcher)
    }

    fun knownSymbols(): Flow<List<String>> = articleDao.knownSymbols()

    fun feedHealth(): Flow<List<FeedStateEntity>> = feedStateDao.observeAll()

    fun configuredFeeds(): Flow<List<FeedEntity>> = feedDao.observeAll()

    fun muteRules(): Flow<List<MuteRule>> =
        muteDao.observeAll().map { rows -> rows.map { MuteRule(parseKind(it.kind), it.value) } }

    suspend fun muteRulesNow(): List<MuteRule> = withContext(ioDispatcher) {
        muteDao.all().map { MuteRule(parseKind(it.kind), it.value) }
    }

    suspend fun addMute(rule: MuteRule) = withContext(ioDispatcher) {
        if (rule.value.isBlank()) return@withContext
        muteDao.add(
            MuteRuleEntity(rule.key, rule.kind.name, rule.value.trim(), clock())
        )
    }

    suspend fun removeMute(rule: MuteRule) = withContext(ioDispatcher) { muteDao.remove(rule.key) }

    private fun parseKind(name: String): MuteKind =
        MuteKind.entries.firstOrNull { it.name == name } ?: MuteKind.KEYWORD

    /**
     * Upcoming events, from the start of today.
     *
     * Bounded at the day boundary rather than at `now` so an ex-date this morning does not
     * vanish from the calendar at 09:16.
     */
    fun upcomingEvents(): Flow<List<UpcomingEvent>> =
        calendarDao.observeFrom(startOfToday()).map { rows -> rows.map { it.toDomain() } }

    /**
     * Every stored story mentioning a symbol, unbounded by the feed's retention window.
     *
     * Deliberately not filtered by [Retention.cutoffMillis] the way the main feed is —
     * followed companies keep ninety days, and a timeline that hid eighty-three of them
     * would defeat its own purpose.
     */
    fun storiesForSymbol(symbol: String): Flow<List<ScoredArticle>> =
        articleDao.storiesForSymbol(symbol.uppercase())
            .combine(importance) { list, model ->
                FeedRanking.rank(list.map { it.toSummary() }, clock(), model)
            }
            .flowOn(computeDispatcher)

    /** Each article of [storiesForSymbol]'s stories, for the News tab to group by event. */
    fun versionsForSymbol(symbol: String): Flow<List<NewsVersion>> =
        articleDao.versionsForSymbol(symbol.uppercase())
            .map { rows -> rows.map { it.toVersion() } }
            .flowOn(computeDispatcher)

    fun eventsForSymbol(symbol: String): Flow<List<UpcomingEvent>> =
        calendarDao.observeForSymbol(symbol.uppercase()).map { rows -> rows.map { it.toDomain() } }

    /** Every board meeting for results still kept, past and coming, by symbol. */
    fun resultsMeetings(): Flow<Map<String, List<ResultsMeeting>>> = calendarDao.observeResults()
        .map { rows -> rows.groupBy({ it.symbol }) { ResultsMeeting(it.dateMillis, it.seenAt, it.title) } }

    /** When NSE's list of board meetings last came without fail, whether or not it had anything new. */
    suspend fun resultsMeetingsAt(): Long? =
        feedStateDao.get(DefaultFeeds.NSE_FEEDS.first { it.kind == FeedKind.NSE_BOARD_MEETING }.id)?.lastSuccessAt

    private suspend fun storeCalendar(events: List<UpcomingEvent>) {
        if (events.isEmpty()) return
        val at = clock()
        calendarDao.store(
            events.map {
                CalendarEventEntity(
                    id = it.id,
                    symbol = it.symbol,
                    type = it.type.name,
                    title = it.title,
                    dateMillis = it.dateMillis,
                    sourceFeedId = it.sourceFeedId,
                    seenAt = at,
                )
            }
        )
    }

    private fun startOfToday(): Long = java.time.ZonedDateTime
        .ofInstant(java.time.Instant.ofEpochMilli(clock()), MarketClock.ZONE)
        .toLocalDate()
        .atStartOfDay(MarketClock.ZONE)
        .toInstant()
        .toEpochMilli()

    /**
     * Adds any built-in feed this install has not been offered yet.
     *
     * Not "seed when empty" — that stranded every existing install when the NSE feeds
     * shipped, because their table was already populated and this never ran again. Not a
     * merge on every launch either, which would resurrect feeds the user deleted on
     * purpose. The offered-set is what separates the two cases.
     */
    suspend fun ensureFeedsSeeded() = withContext(ioDispatcher) {
        retireFeeds()
        val existing = feedDao.all().mapTo(HashSet()) { it.id }
        val everSeeded = feedPreferences.everSeeded
        val shipped = DefaultFeeds.ALL.map { it.id }
        val missing = FeedSeeding.missingIds(shipped, existing, everSeeded).toSet()

        if (missing.isNotEmpty()) {
            feedDao.upsertAll(
                DefaultFeeds.ALL
                    .withIndex()
                    .filter { it.value.id in missing }
                    .map { (index, feed) ->
                        FeedEntity(
                            id = feed.id,
                            name = feed.name,
                            url = feed.url,
                            tier = feed.tier.name,
                            kind = feed.kind.name,
                            categoryHint = feed.categoryHint?.name,
                            // Honoured rather than forced on: a built-in that ships off
                            // is shipping off for a reason.
                            enabled = feed.enabled,
                            builtIn = true,
                            position = index,
                        )
                    }
            )
        }
        // Recorded even when nothing was inserted, so an install that predates this
        // bookkeeping does not re-offer feeds it has already seen and removed.
        feedPreferences.everSeeded = FeedSeeding.seededAfter(shipped, everSeeded)

        applyNseEnableCorrection(existing + missing)
    }

    /**
     * Clears what older versions left behind: the World tab's feeds and stories, and built-in
     * feeds that stopped publishing. Runs once.
     *
     * Saved World stories stay under Saved. A feed the reader added to World themselves is
     * switched off rather than deleted, so its general news does not pour into Markets.
     */
    private suspend fun retireFeeds() {
        if (FeedSeeding.REMOVE_WORLD in feedPreferences.corrections) return
        feedDao.deleteRetired(DefaultFeeds.ALL.map { it.id })
        feedDao.switchOffTopics(FeedSeeding.WORLD_TOPICS)
        articleDao.deleteRetired(FeedSeeding.WORLD_TOPICS, FeedSeeding.DEAD_FEEDS)
        articleDao.moveToGeneral(FeedSeeding.WORLD_TOPICS)
        feedPreferences.corrections += FeedSeeding.REMOVE_WORLD
    }

    /**
     * Switches on the NSE filing feeds for installs that were offered them switched off.
     *
     * Runs exactly once. A user who turns them back off after this has made a decision,
     * and re-asserting it on every launch would be the app arguing with them.
     */
    private suspend fun applyNseEnableCorrection(existing: Set<String>) {
        val applied = feedPreferences.corrections
        if (FeedSeeding.ENABLE_NSE_FEEDS in applied) return
        val targets = FeedSeeding.correctionTargets(
            correction = FeedSeeding.ENABLE_NSE_FEEDS,
            applied = applied,
            candidates = DefaultFeeds.NSE_FEEDS.map { it.id },
            existing = existing,
        )
        for (id in targets) feedDao.setEnabled(id, true)
        feedPreferences.corrections = applied + FeedSeeding.ENABLE_NSE_FEEDS
    }

    suspend fun saveFeed(feed: FeedEntity) = withContext(ioDispatcher) { feedDao.upsert(feed) }

    /**
     * The configured feeds, as a file.
     *
     * Feed configuration is the one part of this app genuinely expensive to lose: the
     * articles regenerate on the next sync, but a feed list is an accumulation of URLs
     * found over months, several of which no longer appear anywhere obvious on the sites
     * that publish them.
     *
     * Built-in feeds are included. They are exported for their edits — a renamed or
     * disabled built-in is a decision worth carrying to a new phone — and the file says
     * nothing about which were built in, so a restore onto a build with a different seed
     * list simply treats them as feeds.
     */
    suspend fun exportFeeds(books: Map<String, String> = emptyMap()): String = withContext(ioDispatcher) {
        BackupJson.encode(
            records = FeedBackup.toRecords(feedDao.all().map { it.toRecord() }),
            exportedAtIso = OffsetDateTime.ofInstant(
                Instant.ofEpochMilli(clock()),
                ZoneId.systemDefault(),
            ).toString(),
            books = books,
        )
    }

    /**
     * Folds a backup file into the configured feeds.
     *
     * Merge, never replace — see [FeedBackup.merge]. Nothing is deleted, polling state is
     * untouched, and a feed already present keeps its id so its history survives.
     *
     * @throws com.abhinavxt.newsforge.data.net.BackupFormatException if the file is not a
     *   backup this build can read.
     */
    suspend fun importFeeds(text: String): FeedMergeResult = withContext(ioDispatcher) {
        val rows = BackupJson.decode(text)
        val restored = FeedBackup.fromRecords(rows).filterNot { it.categoryHint in FeedSeeding.WORLD_TOPICS || it.id in FeedSeeding.DEAD_FEEDS }
        val existing = feedDao.all()
        val result = FeedBackup.merge(
            existing = existing.map { it.toRecord() },
            restored = restored,
            newId = { Ingest.idFor(it.url) },
        )

        if (result.toSave.isNotEmpty()) {
            val builtIn = existing.associate { it.id to it.builtIn }
            feedDao.upsertAll(
                result.toSave.map { record ->
                    // builtIn is never taken from the file: whether a feed ships with the
                    // app is a fact about this build, and a crafted file must not be able
                    // to make a row undeletable.
                    record.toEntity(builtIn = builtIn[record.id] ?: false)
                }
            )
        }
        Log.i(TAG, "import: +${result.added} ~${result.updated} =${result.unchanged}")
        // Counted against what the file actually contained, so a row dropped for having
        // no URL and a row dropped for repeating one already in the file both show up.
        // Silence about either would make a half-read file look like a clean restore.
        result.copy(
            skipped = rows.size - (result.added + result.updated + result.unchanged)
        )
    }

    /**
     * Restores a built-in feed to its shipped definition.
     *
     * @return false when the id is not a built-in. Leaves [FeedEntity.enabled] alone: a
     *   feed you deliberately switched off should not switch itself back on because you
     *   fixed a typo in its name.
     */
    suspend fun resetFeed(id: String): Boolean = withContext(ioDispatcher) {
        val shipped = DefaultFeeds.byId(id) ?: return@withContext false
        val current = feedDao.all().firstOrNull { it.id == id }
        feedDao.upsert(
            FeedEntity(
                id = shipped.id,
                name = shipped.name,
                url = shipped.url,
                tier = shipped.tier.name,
                kind = shipped.kind.name,
                categoryHint = shipped.categoryHint?.name,
                enabled = current?.enabled ?: true,
                builtIn = true,
                position = current?.position ?: 0,
            )
        )
        true
    }

    suspend fun setFeedEnabled(id: String, enabled: Boolean) =
        withContext(ioDispatcher) { feedDao.setEnabled(id, enabled) }

    /** @return false when the id refers to a built-in, which cannot be deleted. */
    suspend fun deleteFeed(id: String): Boolean =
        withContext(ioDispatcher) { feedDao.deleteCustom(id) > 0 }

    /**
     * Fetches a URL once and reports what came back, without storing anything.
     *
     * The point is to make a bad URL fail loudly at the moment it is typed rather than
     * silently for a week — which is exactly how the seeded publisher feeds could have
     * gone wrong unnoticed.
     */
    suspend fun testFeed(url: String, kind: FeedKind = FeedKind.RSS): String =
      withContext(ioDispatcher) {
        val target = FeedValidation.normalizeUrl(url)
        // Always primes: a test is a one-off and must not depend on whether a refresh
        // happened to run first.
        var result = fetchForTest(target, kind, prime = kind.isNse)
        if (kind.isNse && isRejection(result)) {
            // The same recovery the refresh does, for the same reason. A test that
            // reports a block on a URL that works a minute later is worse than no test.
            fetcher.resetNseSession()
            result = fetchForTest(target, kind, prime = true)
        }

        when (result) {
            is FetchResult.Failure -> when {
                NseSession.isRejectionStatus(result.status) && kind.isNse ->
                    "NSE refused the session (HTTP ${result.status}) — the URL may still be fine"
                result.status > 0 -> "HTTP ${result.status}: ${result.message}"
                else -> result.message
            }
            is FetchResult.NotModified -> "Server says unchanged"
            is FetchResult.Success -> when {
                kind.isNse && NseSession.isBlocked(result.bytes) ->
                    "NSE served a block page, not data — the URL may still be fine"
                else -> try {
                    val count = if (kind.isNse) {
                        NseJson.parse(kind, result.bytes).size
                    } else {
                        FeedParser.parse(result.bytes).items.size
                    }
                    when {
                        count > 0 -> "OK — $count items"
                        // Real JSON with nothing in it: either an empty trading day or
                        // every row filtered as routine paperwork.
                        kind.isNse -> "Fetched, but no material filings right now"
                        else -> "Parsed, but no items in it"
                    }
                } catch (e: FeedParseException) {
                    "Not a feed: ${e.message}"
                }
            }
        }
    }

    private suspend fun fetchForTest(url: String, kind: FeedKind, prime: Boolean): FetchResult =
        fetcher.fetch(
            url = url,
            validators = null,
            referer = if (kind.isNse) NseSession.refererFor(kind) else null,
            prime = prime,
        )

    private fun isRejection(result: FetchResult): Boolean = when (result) {
        is FetchResult.Failure -> NseSession.isRejectionStatus(result.status)
        is FetchResult.Success -> NseSession.isBlocked(result.bytes)
        is FetchResult.NotModified -> false
    }

    private suspend fun activeFeeds(): List<FeedSource> {
        ensureFeedsSeeded()
        return feedDao.all()
            .filter { it.enabled }
            .map { entity ->
                FeedSource(
                    id = entity.id,
                    name = entity.name,
                    url = entity.url,
                    tier = enumOrDefault(entity.tier, SourceTier.AGGREGATOR),
                    kind = enumOrDefault(entity.kind, FeedKind.RSS),
                    categoryHint = entity.categoryHint?.let { hint ->
                        Category.entries.firstOrNull { it.name == hint }
                    },
                    enabled = true,
                )
            }
    }

    private val followedStocks = FollowedStocks(watchlistDao, symbolAlertDao, clock)

    suspend fun exportFollowed(): String = withContext(ioDispatcher) { followedStocks.export() }

    /** See [FollowedStocks.restore]. */
    suspend fun restoreFollowed(raw: String): FollowedRestore = withContext(ioDispatcher) { followedStocks.restore(raw) }

    private val savedMutes = SavedMutes(muteDao, clock)

    suspend fun exportMutes(): String = withContext(ioDispatcher) { savedMutes.export() }

    /** See [SavedMutes.restore]. */
    suspend fun restoreMutes(raw: String): MuteRestore = withContext(ioDispatcher) { savedMutes.restore(raw) }

    fun watchlist(): Flow<List<String>> = watchlistDao.observeSymbols()

    fun watchlistTiers(): Flow<Map<String, WatchTier>> =
        watchlistView().map { it.effective }

    /**
     * Share of the portfolio per symbol, as the desk reported it.
     *
     * Already stored by [applyPositions] and, until now, read by nothing. A tier says
     * what kind of exposure a name is; this says how much of the account is behind it,
     * which is what separates the position that can move your month from the one bought
     * to have a reason to pay attention. Desk rows only — a name followed by hand has no
     * weight, and inventing one would be worse than leaving it blank.
     */
    fun watchlistWeights(): Flow<Map<String, Double>> = watchlistDao.observeAll().map { rows ->
        rows.asSequence()
            .filter { it.source == WatchSource.DESK.name }
            .mapNotNull { row -> row.weight?.let { row.symbol to it } }
            .toMap()
    }

    /**
     * The watchlist split by source, for screens that have to explain a tier as well as
     * apply it. One subscription; the three maps are derived from the same rows.
     */
    fun watchlistView(): Flow<WatchlistView> = watchlistDao.observeAll().map { rows ->
        val manual = rows.filter { it.source == WatchSource.MANUAL.name }
        val desk = rows.filter { it.source == WatchSource.DESK.name }
        WatchlistView(
            effective = strongest(rows),
            manual = manual.associate { it.symbol to WatchTier.parse(it.tier) },
            desk = desk.associate { it.symbol to WatchTier.parse(it.tier) },
        )
    }

    /**
     * The effective tier per symbol: the stronger of what you set and what you hold.
     *
     * A symbol can have a row from each source. Taking the maximum means buying something
     * on margin raises how loudly it interrupts you without discarding the tier you chose,
     * and selling it drops back to that tier rather than to silence.
     */
    private fun strongest(rows: List<WatchlistEntity>): Map<String, WatchTier> {
        val out = HashMap<String, WatchTier>(rows.size)
        for (row in rows) {
            val tier = WatchTier.parse(row.tier)
            val held = out[row.symbol]
            if (held == null || tier.order > held.order) out[row.symbol] = tier
        }
        return out
    }

    /** Sets a symbol's tier by hand, adding it to the watchlist if it is not there yet. */
    suspend fun setWatchTier(symbol: String, tier: WatchTier) = withContext(ioDispatcher) {
        val normalised = symbol.trim().uppercase()
        // Always written as MANUAL. Editing a tier the desk supplied does not take the
        // row over — it adds your own opinion next to it, which the next snapshot is
        // then free to disagree with without erasing what you said.
        watchlistDao.add(
            WatchlistEntity(normalised, WatchSource.MANUAL.name, clock(), tier.name)
        )
    }

    /**
     * Every symbol worth having a price for: tagged in stored news, or followed.
     *
     * The watchlist is included even when nothing has been written about a name today —
     * those are the ones you would open the app to check.
     */
    suspend fun pricedSymbols(): Set<String> = withContext(ioDispatcher) {
        val tagged = articleDao.distinctSymbols()
        val followed = watchlistDao.symbols()
        (tagged + followed).mapTo(HashSet()) { it.uppercase() }
    }

    suspend fun watchlistSymbols(): Map<String, WatchTier> = withContext(ioDispatcher) {
        strongest(watchlistDao.entries())
    }

    /** Companies whose alert level differs from the default; everything else is default. */
    fun alertLevels(): Flow<Map<String, CompanyAlertLevel>> =
        symbolAlertDao.observeAll().map { rows -> rows.toLevels() }

    suspend fun alertLevelsNow(): Map<String, CompanyAlertLevel> = withContext(ioDispatcher) {
        symbolAlertDao.all().toLevels()
    }

    /**
     * Sets how loudly one company may interrupt.
     *
     * Kept when the company is unfollowed, deliberately: it only takes effect for names
     * on the watchlist, and following a name again should bring back what you chose for
     * it rather than quietly resetting it.
     */
    suspend fun setAlertLevel(symbol: String, level: CompanyAlertLevel) =
        withContext(ioDispatcher) {
            val normalised = symbol.trim().uppercase()
            if (level == CompanyAlertLevel.DEFAULT) {
                symbolAlertDao.remove(normalised)
            } else {
                symbolAlertDao.set(SymbolAlertEntity(normalised, level.name, clock()))
            }
        }

    private fun List<SymbolAlertEntity>.toLevels(): Map<String, CompanyAlertLevel> =
        associate { it.symbol to CompanyAlertLevel.parse(it.level) }

    /**
     * Lists the scans picked out, as name to symbols.
     *
     * Each run replaces its own screen and touches no other: one message need not know
     * about every screen there is, so a momentum run must not clear a breakdown list it
     * has never heard of. An empty run is kept rather than deleted — "nothing passed this
     * morning" is an answer, and dropping the screen would make it look like the screener
     * had stopped running.
     */
    fun screens(): Flow<Map<String, List<String>>> = screenDao.observeAll().map { rows ->
        rows.associate { row ->
            row.name to row.symbols.split(',').filter { it.isNotBlank() }
        }.filterValues { it.isNotEmpty() } // a scan with no hits gets no chip
    }

    suspend fun applyScreens(screens: List<ScreenResult>) = withContext(ioDispatcher) {
        if (screens.isEmpty()) return@withContext
        positionRows.adoptOld()
        screenDao.upsertAll(
            screens.map { screen ->
                ScreenResultEntity(
                    name = screen.name,
                    symbols = screen.symbols.joinToString(","),
                    updatedAt = screen.takenAtMillis ?: clock(),
                )
            }
        )
        // A screen nobody has refreshed in a fortnight is a filter no longer
        // produced, and a stale chip is worse than a missing one.
        screenDao.pruneOlderThan(clock() - SCREEN_KEEP_MS)
        Log.i(TAG, "screens: ${screens.joinToString { "${it.name}=${it.symbols.size}" }}")
    }

    /**
     * Portfolio share per symbol, where the desk reported one.
     *
     * Only desk rows carry a weight — a symbol you added by hand is something you want to
     * hear about, not something you are exposed to, and inventing a size for it would let
     * the alert rules act on a number nobody supplied.
     */
    suspend fun positionWeights(): Map<String, Double> = withContext(ioDispatcher) {
        watchlistDao.entriesFrom(WatchSource.DESK.name)
            .mapNotNull { row -> row.weight?.let { row.symbol to it } }
            .toMap()
    }

    /** See [PositionRows.adoptOld]. */
    suspend fun adoptOldDeskRows() = withContext(ioDispatcher) { positionRows.adoptOld() }

    /**
     * Replaces everything the broker account contributed with one snapshot.
     *
     * Wholesale rather than a merge, because the snapshot is the complete truth about
     * your exposure at that moment — a position missing from it is one you no longer
     * hold, and there is no way to say that by adding rows.
     *
     * Manual rows are untouched. That is the entire point of keeping the two sources
     * apart: this runs unattended, several times an hour, and must never be able to
     * delete a name you chose to follow.
     */
    suspend fun applyPositions(snapshot: PositionSnapshot) = withContext(ioDispatcher) {
        positionRows.replace(snapshot)
        Log.i(TAG, "positions: ${snapshot.tiers.size} from the broker")
    }

    /**
     * Stories recent and unread enough to be considered for an alert.
     *
     * Read from the store rather than taken from a refresh's report, because three things
     * refresh — the periodic worker, the live watch and the open feed — and only the
     * first ever alerted. A story stored by either of the others was not new by the time
     * the worker looked, so a filing on a followed company could arrive while the app was
     * closed and never ring. Deduping is the notified table's job, not this query's.
     *
     * Unread only: a story already opened in the app has been seen, which is what an
     * alert is for.
     */
    suspend fun alertCandidates(publishedSince: Long, fetchedAfter: Long): List<AlertCandidate> =
        withContext(ioDispatcher) {
            val tagger = lexicon()
            articleDao.alertCandidates(publishedSince, fetchedAfter)
                .map { row ->
                val version = row.toVersion(tagger.match(row.title))
                AlertCandidate(
                    id = row.id,
                    clusterId = row.clusterId,
                    title = row.title,
                    link = row.link,
                    sourceName = row.sourceName,
                    category = enumOrDefault(row.category, Category.OTHER),
                    tier = enumOrDefault(row.tier, SourceTier.AGGREGATOR),
                    publishedAt = row.publishedAt,
                    symbols = splitTokens(row.symbols).toList(),
                    named = SymbolRenames.current(StoryStocks.inHeadline(row.title, row.summary.takeUnless { version.feedKind.isNse }, tagger)),
                    noiseFor = AlertNoise.of(version, tagger),
                )
            }
        }

    /** Companies an exchange has carried actual results of since [since], not merely a date for them, and when last. */
    suspend fun resultsReportedSince(since: Long): Map<String, Long> = withContext(ioDispatcher) {
        articleDao.officialResults(since)
            .filter { ResultHeadlines.isReport(it.title, it.summary) }
            .sortedBy { it.publishedAt }
            .flatMap { story -> splitTokens(story.symbols).map { it to story.publishedAt } }
            .toMap()
    }

    suspend fun alreadyNotified(since: Long): Set<String> =
        withContext(ioDispatcher) { notifiedDao.recent(since).toSet() }

    /** Forgets what rang for the scan [ruleId], so that its new conditions are heard. The key is `Intraday.scanAlertKey`'s. */
    suspend fun forgetScanAlerts(ruleId: String) = withContext(ioDispatcher) { notifiedDao.forget("scanlive:%:$ruleId") }

    /** Not cancellable: it records what was just posted, and unrecorded it would ring again. */
    suspend fun markNotified(clusterIds: List<String>) = withContext(NonCancellable + ioDispatcher) {
        val at = clock()
        notifiedDao.mark(clusterIds.map { NotifiedEntity(it, at) })
    }

    /**
     * @return true if the symbol is now followed by hand.
     *
     * Only ever touches the manual row. Unfollowing something you also hold leaves the
     * position's row in place — you are still exposed to it, and a long-press in a list
     * is not the way to tell the app otherwise.
     */
    suspend fun toggleWatchlist(symbol: String): Boolean = withContext(ioDispatcher) {
        val normalised = symbol.trim().uppercase()
        val manual = WatchSource.MANUAL.name
        if (watchlistDao.entries().any { it.symbol == normalised && it.source == manual }) {
            watchlistDao.remove(normalised, manual)
            false
        } else {
            watchlistDao.add(
                WatchlistEntity(normalised, manual, clock(), WatchTier.DEFAULT.name)
            )
            true
        }
    }

    suspend fun markRead(clusterId: String, read: Boolean = true) =
        withContext(ioDispatcher) { articleDao.setRead(clusterId, read) }

    /** In chunks: SQLite takes at most 999 values in one query on the oldest phones. */
    suspend fun markAllRead(clusterIds: List<String>) =
        withContext(ioDispatcher) { clusterIds.chunked(500).forEach { articleDao.markRead(it) } }

    suspend fun setSaved(articleId: String, saved: Boolean) =
        withContext(ioDispatcher) { articleDao.setSaved(articleId, saved) }

    suspend fun linkOf(articleId: String): String? =
        withContext(ioDispatcher) { articleDao.linkOf(articleId) }

    /** The stored story a link belongs to, or null for a link the feed never carried. */
    suspend fun storyForLink(link: String): ArticleSummary? =
        withContext(ioDispatcher) { articleDao.storyForLink(link)?.toSummary() }

    /**
     * What a story's outlets agree on, or null when there is too little to say.
     *
     * Read on demand rather than with the feed: the feed query carries one row per story,
     * and pulling every outlet's summary for every story to build briefs nobody opened
     * would be most of a cursor window spent on nothing.
     */
    suspend fun storyBrief(clusterId: String, title: String): StoryBrief? =
        withContext(computeDispatcher) {
            val texts = withContext(ioDispatcher) { articleDao.clusterTexts(clusterId) }
            if (texts.size < 2) return@withContext null
            StoryBriefs.summarize(title, texts.map { OutletText(it.sourceName, it.title, it.summary) })
        }

    /** The outlet whose article is at [link], when the feed carried it. */
    suspend fun outletOf(link: String): String? = withContext(ioDispatcher) { articleDao.outletOf(link) }

    /** Each outlet's headline and summary for one story. */
    suspend fun clusterTexts(clusterId: String): List<ClusterTextRow> =
        withContext(ioDispatcher) { articleDao.clusterTexts(clusterId) }

    /** The same story as each outlet carried it. */
    suspend fun coverage(clusterId: String): List<CoverageRow> =
        withContext(ioDispatcher) { articleDao.coverage(clusterId) }

    suspend fun savedWithoutOfflineCopy(limit: Int): List<String> =
        withContext(ioDispatcher) { articleDao.savedWithoutOfflineCopy(limit) }

    // ----------------------------------------------------------------- write

    /**
     * Polls the enabled feeds and stores what is new.
     *
     * Google News feeds sit out a refresh that follows a success, or a refusal, by under
     * [GOOGLE_GAP_MS]: Google's index runs minutes behind anyway, and two dozen queries a
     * minute is how a phone gets refused by it.
     *
     * @param minGapMillis when a refresh finished less than this ago, that refresh's
     *   report is returned instead of polling again. Zero, the default, always fetches.
     *
     *   Three things drive refreshes — the periodic worker, the live watch, and the feed
     *   while it is open — and they serialise on the same lock. Without a gap, a caller
     *   that arrives mid-sync waits for it to finish and then immediately repeats every
     *   request it just made. Most answer 304, but that is still a round trip per feed
     *   for nothing, on mobile data, during the session.
     */
    suspend fun refresh(minGapMillis: Long = 0L): SyncReport = refreshLock.withLock {
        val previousRun = lastReport
        if (previousRun != null && minGapMillis > 0L &&
            clock() - previousRun.finishedAt < minGapMillis
        ) {
            return@withLock previousRun
        }

        val report = withContext(ioDispatcher) {
            val startedAt = clock()
            val outcomes = ArrayList<FeedOutcome>()
            val candidates = ArrayList<AlertCandidate>()
            // Checked before anything is inserted, so it means "the store was empty",
            // not "the store is small".
            val firstRun = articleDao.count() == 0

            // Before the window below: its one-time clean-up deletes stories nothing new may join.
            val feeds = activeFeeds().filter { feed ->
                if (!feed.url.startsWith(DefaultFeeds.GOOGLE_NEWS)) return@filter true
                val state = feedStateDao.get(feed.id)
                // Asking again straight after "too many requests" only prolongs it.
                val last = if (state?.lastStatus == 429) state.lastAttemptAt else state?.lastSuccessAt
                startedAt - (last ?: 0L) >= GOOGLE_GAP_MS
            }

            // Loaded once for the whole refresh and appended in memory as rows go in, so
            // items arriving in the same sync can cluster with each other and we do not
            // re-query per article.
            val window = articleDao.clusterWindow(Retention.clusterWindowStart(startedAt)).mapTo(ArrayList()) { row ->
                ClusterMember(
                    clusterId = row.clusterId,
                    canonicalUrl = row.canonicalUrl,
                    tokens = splitTokens(row.tokens),
                    symbols = splitTokens(row.symbols),
                    publishedAtMillis = row.publishedAt,
                )
            }
            val tagger = lexicon()
            // Primed once, ahead of the fan-out rather than lazily on the first NSE feed.
            // The cookie jar is shared, so parallel NSE requests would otherwise each
            // decide they needed priming and race to install the same session.
            if (feeds.any { it.kind.isNse }) {
                try {
                    fetcher.primeNse()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "NSE priming failed", e)
                }
            }
            for (attempt in retryRejectedNse(fetchAll(feeds))) {
                outcomes += ingest(attempt, window, candidates, tagger)
            }

            // Compacted, then deleted at the far floor. Compaction is not counted as
            // pruning: nothing left the store, and the health screen's number should
            // keep meaning "stories you can no longer find".
            val compacted = articleDao.compactOlderThan(Retention.cutoffMillis(clock()))
            if (compacted > 0) Log.i(TAG, "compacted $compacted stories to their headline")
            val pruned = articleDao.pruneToHardFloor(Retention.historyCutoffMillis(clock()))
            notifiedDao.pruneOlderThan(Retention.notifiedCutoffMillis(clock()))
            // Calendar entries are kept far longer than articles: a results date that
            // has passed is still the anchor for the next one.
            calendarDao.pruneOlderThan(clock() - CALENDAR_KEEP_MS)
            val finished = clock()
            SyncReport(startedAt, finished, outcomes, pruned, candidates, firstRun)
        }

        lastReport = report
        report
    }

    /** One feed's network attempt, carried from the parallel phase to the serial one. */
    private data class FeedAttempt(
        val feed: FeedSource,
        val attemptedAt: Long,
        val previous: FeedStateEntity?,
        val result: FetchResult,
    ) {
        /**
         * True when the exchange turned us away rather than the feed being wrong.
         *
         * Both shapes count. A 401 is the honest rejection; an HTML block page served
         * with a 200 is the common one, and it is the reason this has to be judged on the
         * body rather than on the status.
         */
        val nseRejected: Boolean
            get() = feed.kind.isNse && when (result) {
                is FetchResult.Failure -> NseSession.isRejectionStatus(result.status)
                is FetchResult.Success -> NseSession.isBlocked(result.bytes)
                is FetchResult.NotModified -> false
            }
    }

    /**
     * Re-establishes the NSE session once and retries only what it refused.
     *
     * Without this a rejection costs a whole cycle: the session is primed at the top of
     * the refresh, and a session that has expired or been dropped between refreshes
     * fails every NSE feed in the run, records three errors and waits fifteen minutes to
     * try again. Overnight that is the difference between having the morning's filings
     * and not.
     *
     * The old cookies are thrown away first, which is the part that makes the retry
     * mean anything: the jar merges by name, so a session the gate has rejected would
     * otherwise be sent right back at it.
     *
     * Exactly one retry, and only for the feeds that were refused. A second would be a
     * loop dressed as resilience, and re-fetching the feeds that succeeded would spend
     * requests on an endpoint that is already unhappy with us.
     */
    private suspend fun retryRejectedNse(attempts: List<FeedAttempt>): List<FeedAttempt> {
        if (attempts.none { it.nseRejected }) return attempts

        val primed = try {
            fetcher.resetNseSession()
            fetcher.primeNse()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "NSE re-prime failed", e)
            false
        }
        if (!primed) return attempts

        // Serial: three feeds at most, and hammering a gate that just refused us with
        // parallel requests is how a soft rejection becomes a hard one.
        return attempts.map { attempt ->
            if (!attempt.nseRejected) return@map attempt
            val attemptedAt = clock()
            val result = try {
                // No validators: a conditional request against a session that has just
                // been rebuilt can come back 304 on the strength of the old one's
                // headers, which would look like success and store nothing.
                fetcher.fetch(
                    url = attempt.feed.url,
                    validators = null,
                    referer = NseSession.refererFor(attempt.feed.kind),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                FetchResult.Failure(-1, e.message ?: e.javaClass.simpleName)
            }
            attempt.copy(attemptedAt = attemptedAt, result = result)
        }
    }

    /**
     * Fetches every feed concurrently, then hands the bodies back in order.
     *
     * Only the network is parallel. Parsing, clustering and insertion stay serial in
     * [refresh], because they share one in-memory cluster window and one write path, and
     * making those concurrent would buy nothing — the time is all in the round trips.
     *
     * Sequential polling could not hold the cadence it promised: twenty feeds at a
     * thirty-second call timeout is ten minutes in the worst case, against a live-watch
     * interval of sixty seconds. The gate keeps that from turning into twenty
     * simultaneous connections on a phone.
     */
    private suspend fun fetchAll(feeds: List<FeedSource>): List<FeedAttempt> = coroutineScope {
        val gate = Semaphore(MAX_CONCURRENT_FETCHES)
        feeds.map { feed ->
            async {
                gate.withPermit {
                    val attemptedAt = clock()
                    val previous = feedStateDao.get(feed.id)
                    val result = try {
                        fetcher.fetch(
                            url = feed.url,
                            validators = CacheValidators(previous?.etag, previous?.lastModified),
                            referer = if (feed.kind.isNse) {
                                NseSession.refererFor(feed.kind)
                            } else {
                                null
                            },
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        FetchResult.Failure(-1, e.message ?: e.javaClass.simpleName)
                    }
                    FeedAttempt(feed, attemptedAt, previous, result)
                }
            }
        }.awaitAll()
    }

    /** Parses and stores one fetched feed. Serial: the cluster window is shared. */
    private suspend fun ingest(
        attempt: FeedAttempt,
        window: MutableList<ClusterMember>,
        candidates: MutableList<AlertCandidate>,
        lexicon: SymbolLexicon,
    ): FeedOutcome {
        val (feed, attemptedAt, previous, result) = attempt

        return when (result) {
            is FetchResult.NotModified -> {
                recordSuccess(
                    feed, previous, result.validators, attemptedAt,
                    itemCount = 0, status = 304,
                )
                FeedOutcome(feed.id, feed.name, FeedOutcome.Status.NOT_MODIFIED, 0, 0, null)
            }

            is FetchResult.Failure -> {
                recordFailure(feed, previous, attemptedAt, result.status, result.message)
                Log.w(TAG, "Feed ${feed.id} failed: ${result.status} ${result.message}")
                FeedOutcome(feed.id, feed.name, FeedOutcome.Status.FAILED, 0, 0, result.message)
            }

            is FetchResult.Success -> {
                // Checked before parsing so the health screen says what actually
                // happened. Left to NseJson this arrives as "Response is not JSON",
                // which reads as a wrong URL and sends you off editing a correct one.
                if (feed.kind.isNse && NseSession.isBlocked(result.bytes)) {
                    recordFailure(
                        feed, previous, attemptedAt,
                        result = NseSession.REJECTED_STATUS,
                        message = NseSession.REJECTED_MESSAGE,
                    )
                    Log.w(TAG, "Feed ${feed.id}: ${NseSession.REJECTED_MESSAGE}")
                    return FeedOutcome(
                        feed.id, feed.name, FeedOutcome.Status.FAILED, 0, 0,
                        NseSession.REJECTED_MESSAGE,
                    )
                }
                val items = try {
                    if (feed.kind.isNse) {
                        // One decode feeds both consumers: the article parser and the
                        // calendar extractor read the same rows.
                        val rows = NseJson.rows(result.bytes)
                        try {
                            filingRows(feed.kind, rows)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // The words are not worth the feed: it is stored as it would be without them.
                            Log.w(TAG, "Words in filings: ${e.javaClass.simpleName}")
                        }
                        storeCalendar(NseFilings.calendarEvents(feed.kind, rows, feed.id))
                        NseFilings.parse(feed.kind, rows)
                    } else {
                        FeedParser.parse(result.bytes).items
                    }
                } catch (e: FeedParseException) {
                    recordFailure(feed, previous, attemptedAt, result = -2, message = e.message)
                    Log.w(TAG, "Feed ${feed.id} did not parse: ${e.message}")
                    return FeedOutcome(
                        feed.id, feed.name, FeedOutcome.Status.FAILED, 0, 0, e.message
                    )
                }
                val inserted = store(
                    // Exchange rows can carry an old date on purpose; a news feed's old item is just old.
                    items.filterNot { !feed.kind.isNse && Ingest.isOld(it.publishedAtMillis, attemptedAt) }
                        .map { Ingest.toArticle(it, feed, attemptedAt, lexicon) },
                    window,
                )
                candidates += inserted
                recordSuccess(feed, previous, result.validators, attemptedAt, items.size)
                FeedOutcome(
                    feed.id, feed.name, FeedOutcome.Status.OK, items.size,
                    inserted.size, null,
                )
            }
        }
    }

    /**
     * Clusters and inserts, skipping anything already stored.
     *
     * @return the rows that were genuinely new, as alert candidates. Returning them
     *   rather than a count is what lets the worker decide on notifications without a
     *   second query for "what changed" — which would be racy against the next sync.
     */
    private suspend fun store(
        candidates: List<NewArticle>,
        window: MutableList<ClusterMember>,
    ): List<AlertCandidate> {
        if (candidates.isEmpty()) return emptyList()

        // A feed can carry the same link twice in one document; keep the first.
        val unique = candidates.distinctBy { it.id }
        val alreadyStored = articleDao.existingIds(unique.map { it.id }).toSet()
        val fresh = unique.filterNot { it.id in alreadyStored }
        if (fresh.isEmpty()) return emptyList()

        val entities = ArrayList<ArticleEntity>(fresh.size)
        val symbolRows = ArrayList<ArticleSymbolEntity>()
        val alerts = ArrayList<AlertCandidate>(fresh.size)

        // Oldest first, so the earliest report of a story becomes the cluster anchor.
        for (article in fresh.sortedBy { it.publishedAt }) {
            val input = ClusterInput(
                id = article.id,
                canonicalUrl = article.canonicalUrl,
                tokens = article.tokens,
                symbols = article.symbols.toSet(),
                publishedAtMillis = article.publishedAt,
            )
            val clusterId = Clusterer.assign(input, window) ?: article.id
            entities += article.toEntity(clusterId)
            symbolRows += article.symbols.map { ArticleSymbolEntity(article.id, it) }
            alerts += AlertCandidate(
                id = article.id,
                clusterId = clusterId,
                title = article.title,
                link = article.link,
                sourceName = article.sourceName,
                category = article.category,
                tier = article.tier,
                publishedAt = article.publishedAt,
                symbols = article.symbols,
                summary = article.summary,
            )
            window += ClusterMember(
                clusterId = clusterId,
                canonicalUrl = input.canonicalUrl,
                tokens = input.tokens,
                symbols = input.symbols,
                publishedAtMillis = input.publishedAtMillis,
            )
        }

        val rowIds = articleDao.insertStories(entities, symbolRows)
        // A -1 row id means the insert was ignored because the row already existed.
        val accepted = HashSet<String>(entities.size)
        for ((index, id) in rowIds.withIndex()) {
            if (id != -1L) accepted += entities[index].id
        }
        return alerts.filter { it.id in accepted }
    }

    private suspend fun recordSuccess(
        feed: FeedSource,
        previous: FeedStateEntity?,
        validators: CacheValidators,
        attemptedAt: Long,
        itemCount: Int,
        // Recorded as sent rather than flattened to 200. Nothing reads the column yet,
        // but a feed answering 304 every cycle and a feed genuinely re-serving the same
        // items look identical once it is, and only one of them means the conditional
        // request is doing its job.
        status: Int = 200,
    ) {
        feedStateDao.upsert(
            FeedStateEntity(
                feedId = feed.id,
                etag = validators.etag,
                lastModified = validators.lastModified,
                lastAttemptAt = attemptedAt,
                lastSuccessAt = attemptedAt,
                lastStatus = status,
                lastError = null,
                lastItemCount = if (itemCount > 0) itemCount else previous?.lastItemCount ?: 0,
                consecutiveFailures = 0,
            )
        )
    }

    private suspend fun recordFailure(
        feed: FeedSource,
        previous: FeedStateEntity?,
        attemptedAt: Long,
        result: Int,
        message: String?,
    ) {
        feedStateDao.upsert(
            FeedStateEntity(
                feedId = feed.id,
                // Validators are kept: a transient failure must not force a full download
                // on the next poll.
                etag = previous?.etag,
                lastModified = previous?.lastModified,
                lastAttemptAt = attemptedAt,
                lastSuccessAt = previous?.lastSuccessAt,
                lastStatus = result,
                lastError = message,
                lastItemCount = previous?.lastItemCount ?: 0,
                consecutiveFailures = (previous?.consecutiveFailures ?: 0) + 1,
            )
        )
    }

    companion object {
        private const val TAG = "NewsRepository"

        private val MARKET_CATEGORIES = Category.entries.map { it.name }
        private const val GOOGLE_GAP_MS = 3L * 60 * 1000

        /**
         * Below this a search matches most of the database.
         *
         * One character is not a query, and four hundred rows for "a" reads as the search
         * being broken rather than as the reader not having finished typing.
         */
        const val MIN_SEARCH_CHARS = 2

        /** Calendar history is cheap and useful; 180 days of it costs almost nothing. */
        private const val CALENDAR_KEEP_MS = 180L * 24 * 60 * 60 * 1000

        /** How long a screen survives without the desk refreshing it. */
        private const val SCREEN_KEEP_MS = 14L * 24 * 60 * 60 * 1000

        /**
         * Feeds polled at once.
         *
         * Held well below OkHttp's own ceiling on purpose. This runs on a phone, often on
         * mobile data, and the aim is to stop one slow feed holding up nineteen others —
         * not to open every connection the device will allow.
         */
        private const val MAX_CONCURRENT_FETCHES = 4
    }
}

// ---------------------------------------------------------------------- mapping

private fun NewArticle.toEntity(clusterId: String) = ArticleEntity(
    id = id,
    clusterId = clusterId,
    feedId = feedId,
    title = title,
    summary = summary,
    link = link,
    canonicalUrl = canonicalUrl,
    sourceName = sourceName,
    category = category.name,
    tier = tier.name,
    feedKind = feedKind.name,
    publishedAt = publishedAt,
    fetchedAt = fetchedAt,
    hadPublishedDate = hadPublishedDate,
    tokens = tokens.joinToString(" "),
    symbols = symbols.joinToString(" "),
    sectors = sectors.joinToString(" "),
)

private fun StoryRow.toSummary(): ArticleSummary {
    val sourceList = sources.orEmpty().split(',')
        .map { it.trim() }
        .filter { it.isNotEmpty() && it != article.sourceName }
        .distinct()
    return ArticleSummary(
        id = article.id,
        clusterId = article.clusterId,
        title = article.title,
        summary = article.summary,
        link = article.link,
        sourceName = article.sourceName,
        // Taken across the cluster, not off the anchor. The anchor is whichever member
        // arrived first, so a wire rewrite landing two minutes ahead of the filing it
        // was written from would otherwise define the story as aggregator-tier general
        // news for as long as it lives.
        //
        // Enum names come from our own writes, but a downgrade could leave an unknown
        // value in the column; defaulting beats crashing the feed.
        category = ClusterFacts.strongestCategory(
            categories,
            enumOrDefault(article.category, Category.OTHER),
        ),
        tier = ClusterFacts.strongestTier(
            tiers,
            enumOrDefault(article.tier, SourceTier.AGGREGATOR),
        ),
        feedKind = enumOrDefault(article.feedKind, FeedKind.RSS),
        publishedAt = article.publishedAt,
        symbols = splitTokens(article.symbols).toList(),
        sectors = splitTokens(article.sectors).toList(),
        outletCount = outletCount,
        // Clamped, because a member with a future timestamp would otherwise produce a
        // negative span and, through it, a nonsensical pickup rate.
        lastPublishedAt = maxOf(lastPublishedAt, article.publishedAt),
        otherSources = sourceList,
        read = article.read,
        saved = article.saved,
    )
}

private fun ArticleEntity.toVersion(named: List<String>) = NewsVersion(
    id = id,
    clusterId = clusterId,
    title = title,
    detail = summary,
    source = sourceName,
    link = link,
    at = publishedAt,
    category = enumOrDefault(category, Category.OTHER),
    tier = enumOrDefault(tier, SourceTier.AGGREGATOR),
    feedKind = enumOrDefault(feedKind, FeedKind.RSS),
    named = named,
    tags = splitTokens(symbols).toList(),
    read = read,
    saved = saved,
)

private fun VersionRow.toVersion() = NewsVersion(
    id = id,
    clusterId = clusterId,
    title = title,
    detail = summary,
    source = sourceName,
    link = link,
    at = publishedAt,
    category = enumOrDefault(category, Category.OTHER),
    tier = enumOrDefault(tier, SourceTier.AGGREGATOR),
    feedKind = enumOrDefault(feedKind, FeedKind.RSS),
    // Read by NewsList, off the query's path.
    named = emptyList(),
    tags = splitTokens(symbols).toList(),
    read = read,
    saved = saved,
)

private fun splitTokens(joined: String): Set<String> =
    if (joined.isBlank()) emptySet() else joined.split(' ').filter { it.isNotEmpty() }.toSet()

private inline fun <reified T : Enum<T>> enumOrDefault(name: String, fallback: T): T =
    enumValues<T>().firstOrNull { it.name == name } ?: fallback

private fun CalendarEventEntity.toDomain() = UpcomingEvent(
    id = id,
    symbol = symbol,
    type = enumOrDefault(type, com.abhinavxt.newsforge.core.calendar.EventType.BOARD_MEETING),
    title = title,
    dateMillis = dateMillis,
    sourceFeedId = sourceFeedId,
)

// ------------------------------------------------------------------- backup mapping

/**
 * Only the fields the reader chose.
 *
 * `builtIn` and everything in `feed_state` are left behind deliberately — see
 * [com.abhinavxt.newsforge.core.backup.FeedRecord].
 */
private fun FeedEntity.toRecord() = FeedRecord(
    id = id,
    name = name,
    url = url,
    tier = tier,
    kind = kind,
    categoryHint = categoryHint,
    enabled = enabled,
    position = position,
)

private fun FeedRecord.toEntity(builtIn: Boolean) = FeedEntity(
    // Present by the time this runs: merge fills it in for new feeds.
    id = id.orEmpty(),
    name = name,
    url = url,
    tier = tier,
    kind = kind,
    categoryHint = categoryHint,
    enabled = enabled,
    builtIn = builtIn,
    position = position,
)
