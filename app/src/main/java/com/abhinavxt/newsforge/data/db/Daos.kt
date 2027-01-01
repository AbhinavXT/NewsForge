package com.abhinavxt.newsforge.data.db

import com.abhinavxt.newsforge.core.desk.DeskNotices
import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** Projection used to rebuild [com.abhinavxt.newsforge.core.dedupe.ClusterMember] rows. */
data class ClusterWindowRow(
    val id: String,
    val clusterId: String,
    val canonicalUrl: String,
    val tokens: String,
    val symbols: String,
    val publishedAt: Long,
)

/**
 * One story: the cluster anchor, plus what the rest of the cluster says about it.
 *
 * The extra columns exist because the anchor is only the member that arrived first, and
 * ranking the story off it throws away the filing sitting two rows down. See
 * [com.abhinavxt.newsforge.core.dedupe.ClusterFacts].
 */
data class StoryRow(
    @Embedded val article: ArticleEntity,
    /** Distinct outlets, not rows — one article syndicated twice is one outlet. */
    val outletCount: Int,
    val sources: String?,
    /** Every tier present in the cluster, comma-separated, as GROUP_CONCAT emits them. */
    val tiers: String?,
    /** Every category present in the cluster, same shape. */
    val categories: String?,
    /** Newest member's timestamp, which with the anchor's gives the pickup span. */
    val lastPublishedAt: Long,
)

/** One article of a story, with its story's read and saved marks; see [ArticleDao.versionsForSymbol]. */
data class VersionRow(
    val id: String,
    val clusterId: String,
    val title: String,
    val summary: String?,
    val link: String,
    val sourceName: String,
    val category: String,
    val tier: String,
    val feedKind: String,
    val publishedAt: Long,
    val symbols: String,
    val read: Boolean,
    val saved: Boolean,
)

/** One outlet's version of a story. */
/** One outlet's text for a story; see [ArticleDao.clusterTexts]. */
data class ClusterTextRow(
    val sourceName: String,
    val title: String,
    val summary: String?,
)

data class CoverageRow(
    val id: String,
    val title: String,
    val sourceName: String,
    val link: String,
    val publishedAt: Long,
)

/**
 * Most stories one query will return.
 *
 * Not a preference — a limit on how much can be moved through a cursor at once. Android
 * hands a query's rows over in a two-megabyte window, and with a few hundred summaries in
 * the result that window runs out partway down: the read fails outright rather than
 * slowing down, which is what "Couldn't read row N from CursorWindow" means.
 *
 * Far more than the feed shows. It leads with two stories over capped sections, so the
 * hundreds below the cut were being read, ranked and filtered to be discarded. The one
 * thing lost is a story old enough to fall past the cut that would still have outranked
 * everything above it, which retention already makes unlikely.
 */
const val FEED_LIMIT = 400

/** Most articles read for one stock's News tab, several to a story. */
const val VERSION_LIMIT = 1500

/**
 * Outlets named per story before the list is cut off.
 *
 * `GROUP_CONCAT` has no bound of its own, and a Google News query feed can put dozens of
 * outlets in one cluster — which is the same unbounded-column shape that overflowed the
 * cursor window at scale. The card shows a count and the sheet lists names; past a dozen
 * neither is reading them.
 */
const val OUTLET_LIMIT = 12

/**
 * Bars returned for one chart.
 *
 * Two years of daily history, or a couple of sessions of one-minute bars — past which a
 * phone-sized chart is drawing several bars to the pixel and the reader cannot tell them
 * apart anyway. The same cursor-window ceiling that bounds the story queries applies, and
 * these rows are small but numerous.
 */
const val CANDLE_LIMIT = 800

@Dao
interface ArticleDao {

    /**
     * Ignores rather than replaces on conflict: an article already stored keeps its
     * cluster assignment and its read/saved flags, which a REPLACE would silently wipe
     * every time the same item reappeared in a feed.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertArticles(articles: List<ArticleEntity>): List<Long>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertSymbols(rows: List<ArticleSymbolEntity>)

    /**
     * Articles and their symbol rows, together or not at all.
     *
     * Separately, a failure between the two left stories stored with no tags — invisible
     * to every symbol timeline and watchlist alert, and never repaired, because the next
     * sync sees the article as already stored and skips it.
     */
    @Transaction
    suspend fun insertStories(
        articles: List<ArticleEntity>,
        symbols: List<ArticleSymbolEntity>,
    ): List<Long> {
        val rowIds = insertArticles(articles)
        insertSymbols(symbols)
        return rowIds
    }

    @Query("SELECT id FROM article WHERE id IN (:ids)")
    suspend fun existingIds(ids: List<String>): List<String>

    @Transaction
    @Query(
        "SELECT id, clusterId, canonicalUrl, tokens, symbols, publishedAt FROM article " +
            "WHERE publishedAt >= :since"
    )
    suspend fun clusterWindow(since: Long): List<ClusterWindowRow>

    /**
     * One row per story, newest first.
     *
     * Saved rows are included regardless of [since]. They were already exempt from
     * pruning, but this query was bounded by the same cutoff — so a starred story
     * survived in the database and silently disappeared from the Saved chip after a
     * week, which is the opposite of what starring it meant.
     *
     * `a.clusterId = a.id` selects the anchor. The correlated subqueries are cheap here
     * because clusterId is indexed and the window is a few days at most.
     */
    @Transaction
    @Query(
        "SELECT a.*, " +
            "(SELECT COUNT(DISTINCT b.sourceName) FROM article b " +
            " WHERE b.clusterId = a.clusterId) AS outletCount, " +
            "(SELECT GROUP_CONCAT(s) FROM (SELECT DISTINCT b.sourceName AS s " +
            " FROM article b WHERE b.clusterId = a.clusterId LIMIT :outlets)) AS sources, " +
            "(SELECT GROUP_CONCAT(DISTINCT b.tier) FROM article b " +
            " WHERE b.clusterId = a.clusterId) AS tiers, " +
            "(SELECT GROUP_CONCAT(DISTINCT b.category) FROM article b " +
            " WHERE b.clusterId = a.clusterId) AS categories, " +
            "(SELECT MAX(b.publishedAt) FROM article b " +
            " WHERE b.clusterId = a.clusterId) AS lastPublishedAt " +
            "FROM article a " +
            "WHERE a.clusterId = a.id AND (a.publishedAt >= :since OR a.saved = 1) " +
            "AND a.category IN (:categories) " +
            "ORDER BY a.publishedAt DESC LIMIT :limit"
    )
    fun stories(
        since: Long,
        /**
         * Stored category names to include — one desk's worth. Filtered in SQL rather than
         * after, so a busy day of world news cannot push market stories past [limit].
         */
        categories: List<String>,
        limit: Int = FEED_LIMIT,
        outlets: Int = OUTLET_LIMIT,
    ): Flow<List<StoryRow>>

    /** As [stories], restricted to clusters that mention one of [symbols]. */
    @Transaction
    @Query(
        "SELECT a.*, " +
            "(SELECT COUNT(DISTINCT b.sourceName) FROM article b " +
            " WHERE b.clusterId = a.clusterId) AS outletCount, " +
            "(SELECT GROUP_CONCAT(s) FROM (SELECT DISTINCT b.sourceName AS s " +
            " FROM article b WHERE b.clusterId = a.clusterId LIMIT :outlets)) AS sources, " +
            "(SELECT GROUP_CONCAT(DISTINCT b.tier) FROM article b " +
            " WHERE b.clusterId = a.clusterId) AS tiers, " +
            "(SELECT GROUP_CONCAT(DISTINCT b.category) FROM article b " +
            " WHERE b.clusterId = a.clusterId) AS categories, " +
            "(SELECT MAX(b.publishedAt) FROM article b " +
            " WHERE b.clusterId = a.clusterId) AS lastPublishedAt " +
            "FROM article a " +
            "WHERE a.clusterId = a.id AND (a.publishedAt >= :since OR a.saved = 1) " +
            "AND a.clusterId IN (" +
            "  SELECT c.clusterId FROM article c " +
            "  JOIN article_symbol s ON s.articleId = c.id WHERE s.symbol IN (:symbols)" +
            ") " +
            "ORDER BY a.publishedAt DESC LIMIT :limit"
    )
    fun storiesForSymbols(
        since: Long,
        symbols: List<String>,
        limit: Int = FEED_LIMIT,
        outlets: Int = OUTLET_LIMIT,
    ): Flow<List<StoryRow>>

    @Query("SELECT DISTINCT symbol FROM article_symbol ORDER BY symbol")
    fun knownSymbols(): Flow<List<String>>

    /**
     * Stories matching typed words, newest first, across a wider window than the feed.
     *
     * A query, not a filter over what happens to be loaded. The feed reads the most recent
     * few hundred anchors, so filtering those in memory could only ever search what was
     * already on screen — a saved story from last week was findable by scrolling and not
     * by searching for it, which is the wrong way round.
     *
     * A full-text index rather than LIKE. LIKE was the right call for a week of news: a
     * few thousand rows scan in milliseconds, and FTS would have been a virtual table and
     * a migration to win time that was not being lost. It stops being right on two counts
     * once history is kept. The corpus grows by an order of magnitude, and LIKE's matching
     * was never what a search should do anyway — `%rate%` finds "corporate", two words
     * only match if they sit side by side, and only the cluster's anchor was looked at.
     *
     * A ticker is still matched exactly rather than as a word: "BEL" appearing inside
     * "NIFTYBEES" is not a story about BEL. See [ArticleSearchSchema.SEARCH_TEXT].
     *
     * @param match built by `SearchQuery.toMatch`, never raw input — FTS has its own query
     *   syntax, and an unbalanced quote typed into the search box is a SQL error.
     */
    @Transaction
    @Query(ArticleSearchSchema.SEARCH_TEXT)
    fun searchText(
        match: String,
        symbol: String,
        since: Long,
        limit: Int = FEED_LIMIT,
        outlets: Int = OUTLET_LIMIT,
    ): Flow<List<StoryRow>>

    /** By ticker alone, for input with no searchable words. See [ArticleSearchSchema]. */
    @Transaction
    @Query(ArticleSearchSchema.SEARCH_SYMBOL)
    fun searchSymbol(
        symbol: String,
        since: Long,
        limit: Int = FEED_LIMIT,
        outlets: Int = OUTLET_LIMIT,
    ): Flow<List<StoryRow>>

    /** One-shot version, for callers that want the set rather than to watch it. */
    @Query("SELECT DISTINCT symbol FROM article_symbol")
    suspend fun distinctSymbols(): List<String>

    @Query("UPDATE article SET read = :read WHERE clusterId = :clusterId")
    suspend fun setRead(clusterId: String, read: Boolean)

    @Query("UPDATE article SET read = 1 WHERE clusterId IN (:clusterIds)")
    suspend fun markRead(clusterIds: List<String>)

    @Query("UPDATE article SET saved = :saved WHERE id = :id")
    suspend fun setSaved(id: String, saved: Boolean)

    /**
     * Shrinks stories older than the feed's window to their headline, rather than
     * deleting them. See [ArticleSearchSchema.COMPACT] for what is kept and why.
     *
     * @return rows compacted this run; zero once everything old already is.
     */
    @Query(ArticleSearchSchema.COMPACT)
    suspend fun compactOlderThan(cutoff: Long): Int

    /**
     * The hard floor, applied to everything unsaved regardless of watchlist.
     *
     * The only pass that deletes articles. Everything younger is kept — whole if it is
     * inside the feed's window or about a followed company, compacted to its headline
     * otherwise — so this is where a story finally becomes unfindable.
     */
    @Query("DELETE FROM article WHERE publishedAt < :cutoff AND saved = 0")
    suspend fun pruneToHardFloor(cutoff: Long): Int

    @Query("DELETE FROM article WHERE (category IN (:categories) OR feedId IN (:feeds)) AND saved = 0")
    suspend fun deleteRetired(categories: Set<String>, feeds: Set<String>)

    @Query("UPDATE article SET category = 'OTHER' WHERE category IN (:categories)")
    suspend fun moveToGeneral(categories: Set<String>)

    /**
     * Bounded like every other story query, and for the same reason.
     *
     * This one was not, which made it the last place the cursor window could still be
     * overflowed: ninety days of coverage for a heavily-reported name is exactly the
     * shape of result [FEED_LIMIT] exists to prevent, and it fails as a hard read error
     * partway down rather than as a slow screen.
     */
    @Transaction
    @Query(
        "SELECT a.*, " +
            "(SELECT COUNT(DISTINCT b.sourceName) FROM article b " +
            " WHERE b.clusterId = a.clusterId) AS outletCount, " +
            "(SELECT GROUP_CONCAT(s) FROM (SELECT DISTINCT b.sourceName AS s " +
            " FROM article b WHERE b.clusterId = a.clusterId LIMIT :outlets)) AS sources, " +
            "(SELECT GROUP_CONCAT(DISTINCT b.tier) FROM article b " +
            " WHERE b.clusterId = a.clusterId) AS tiers, " +
            "(SELECT GROUP_CONCAT(DISTINCT b.category) FROM article b " +
            " WHERE b.clusterId = a.clusterId) AS categories, " +
            "(SELECT MAX(b.publishedAt) FROM article b " +
            " WHERE b.clusterId = a.clusterId) AS lastPublishedAt " +
            "FROM article a " +
            "WHERE a.clusterId = a.id " +
            "AND a.clusterId IN (" +
            "  SELECT c.clusterId FROM article c " +
            "  JOIN article_symbol s ON s.articleId = c.id WHERE s.symbol = :symbol" +
            ") " +
            "ORDER BY a.publishedAt DESC LIMIT :limit"
    )
    fun storiesForSymbol(
        symbol: String,
        limit: Int = FEED_LIMIT,
        outlets: Int = OUTLET_LIMIT,
    ): Flow<List<StoryRow>>

    /**
     * Every article of the stories [storiesForSymbol] can return, not only the first of each.
     * First articles come first, so the limit never drops a story, and the text is cut to keep
     * clear of the cursor window.
     */
    @Transaction
    @Query(
        "SELECT a.id, a.clusterId, a.title, substr(a.summary, 1, 300) AS summary, a.link, a.sourceName, " +
            "a.category, a.tier, a.feedKind, a.publishedAt, a.symbols, x.read AS read, x.saved AS saved " +
            "FROM article a JOIN article x ON x.id = a.clusterId " +
            "WHERE a.clusterId IN (" +
            "  SELECT c.clusterId FROM article c " +
            "  JOIN article_symbol s ON s.articleId = c.id WHERE s.symbol = :symbol" +
            ") " +
            "ORDER BY a.id = a.clusterId DESC, a.publishedAt DESC LIMIT :limit"
    )
    fun versionsForSymbol(symbol: String, limit: Int = VERSION_LIMIT): Flow<List<VersionRow>>

    @Query("SELECT COUNT(*) FROM article")
    suspend fun count(): Int

    @Query("SELECT link FROM article WHERE id = :id")
    suspend fun linkOf(id: String): String?

    /**
     * The story a link belongs to, as its cluster's anchor.
     *
     * By link, because that is all the reader is opened with. Any member's link finds the
     * story, so reading one outlet's version still knows which companies it is about.
     */
    @Query(
        "SELECT a.*, " +
            "(SELECT COUNT(DISTINCT b.sourceName) FROM article b " +
            " WHERE b.clusterId = a.clusterId) AS outletCount, " +
            "(SELECT GROUP_CONCAT(s) FROM (SELECT DISTINCT b.sourceName AS s " +
            " FROM article b WHERE b.clusterId = a.clusterId LIMIT :outlets)) AS sources, " +
            "(SELECT GROUP_CONCAT(DISTINCT b.tier) FROM article b " +
            " WHERE b.clusterId = a.clusterId) AS tiers, " +
            "(SELECT GROUP_CONCAT(DISTINCT b.category) FROM article b " +
            " WHERE b.clusterId = a.clusterId) AS categories, " +
            "(SELECT MAX(b.publishedAt) FROM article b " +
            " WHERE b.clusterId = a.clusterId) AS lastPublishedAt " +
            "FROM article a " +
            "WHERE a.id = (SELECT c.clusterId FROM article c WHERE c.link = :link LIMIT 1)"
    )
    suspend fun storyForLink(link: String, outlets: Int = OUTLET_LIMIT): StoryRow?

    @Query("SELECT sourceName FROM article WHERE link = :link LIMIT 1")
    suspend fun outletOf(link: String): String?

    /** Every article in one story, one per outlet, oldest first. */
    @Query(
        "SELECT id, title, sourceName, link, publishedAt FROM article " +
            "WHERE clusterId = :clusterId GROUP BY sourceName ORDER BY publishedAt"
    )
    suspend fun coverage(clusterId: String): List<CoverageRow>

    /** Every outlet's headline and summary for one story, for the cross-outlet brief. */
    @Query(
        "SELECT sourceName, title, summary FROM article " +
            "WHERE clusterId = :clusterId GROUP BY sourceName ORDER BY publishedAt LIMIT :limit"
    )
    suspend fun clusterTexts(clusterId: String, limit: Int = OUTLET_LIMIT): List<ClusterTextRow>

    /** Saved stories with no offline copy yet, for the background pass that makes them. */
    @Query(
        "SELECT link FROM article WHERE saved = 1 " +
            "AND link NOT IN (SELECT url FROM offline_article) " +
            "ORDER BY publishedAt DESC LIMIT :limit"
    )
    suspend fun savedWithoutOfflineCopy(limit: Int): List<String>

    /**
     * Unread rows recent enough to alert on, whichever refresh stored them.
     *
     * Bounded on publishedAt first, which is indexed, so this reads a few hours of rows
     * rather than the store.
     */
    @Transaction
    @Query(
        "SELECT * FROM article WHERE publishedAt >= :publishedSince " +
            "AND fetchedAt > :fetchedAfter AND read = 0"
    )
    suspend fun alertCandidates(publishedSince: Long, fetchedAfter: Long): List<ArticleEntity>

    /** Results stories from the exchanges and regulators, read or not. */
    @Transaction
    @Query("SELECT * FROM article WHERE publishedAt >= :publishedSince AND category = 'RESULTS' AND tier = 'OFFICIAL'")
    suspend fun officialResults(publishedSince: Long): List<ArticleEntity>
}

@Dao
interface FeedStateDao {

    @Query("SELECT * FROM feed_state WHERE feedId = :feedId")
    suspend fun get(feedId: String): FeedStateEntity?

    @Query("SELECT * FROM feed_state")
    fun observeAll(): Flow<List<FeedStateEntity>>

    @Upsert
    suspend fun upsert(state: FeedStateEntity)
}

@Dao
interface WatchlistDao {

    @Query("SELECT * FROM watchlist ORDER BY symbol")
    fun observeAll(): Flow<List<WatchlistEntity>>

    @Query("SELECT DISTINCT symbol FROM watchlist ORDER BY symbol")
    fun observeSymbols(): Flow<List<String>>

    @Query("SELECT DISTINCT symbol FROM watchlist")
    suspend fun symbols(): List<String>

    // REPLACE, not IGNORE: a snapshot re-stating a symbol at a new tier has to land, and
    // a manual add of a symbol already followed by hand is an edit, not a duplicate.
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun add(entry: WatchlistEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun addAll(entries: List<WatchlistEntity>)

    /** [addAll] that leaves a row already there as it is. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addMissing(entries: List<WatchlistEntity>)

    /** Runs [block] as one transaction, with whatever it does through any DAO of this database. */
    @Transaction
    suspend fun inOneTransaction(block: suspend () -> Unit) = block()

    @Query("SELECT * FROM watchlist")
    suspend fun entries(): List<WatchlistEntity>

    @Query("SELECT * FROM watchlist WHERE source = :source")
    suspend fun entriesFrom(source: String): List<WatchlistEntity>

    @Query("UPDATE watchlist SET tier = :tier WHERE symbol = :symbol AND source = :source")
    suspend fun setTier(symbol: String, tier: String, source: String)

    @Query("DELETE FROM watchlist WHERE symbol = :symbol AND source = :source")
    suspend fun remove(symbol: String, source: String)

    /** Clears one source wholesale. A snapshot replaces its rows rather than diffing them. */
    @Query("DELETE FROM watchlist WHERE source = :source")
    suspend fun clearSource(source: String)

    /**
     * Swaps in a whole source's rows in one transaction.
     *
     * Delete-then-insert rather than a diff: the snapshot is the complete truth about
     * that source, and a half-applied one — old positions cleared, new ones not yet
     * written — would silence every alert for as long as it lasted.
     */
    @Transaction
    suspend fun replaceSource(source: String, entries: List<WatchlistEntity>) {
        clearSource(source)
        if (entries.isNotEmpty()) addAll(entries)
    }

    /** Re-files one source's rows under another at [tier]; a row already there wins. */
    @Transaction
    suspend fun moveSource(from: String, to: String, tier: String) {
        val there = entriesFrom(to).mapTo(HashSet()) { it.symbol }
        addAll(entriesFrom(from).filter { it.symbol !in there }.map { it.copy(source = to, tier = tier, weight = null) })
        clearSource(from)
    }
}

@Dao
interface NotifiedDao {
    @Query("DELETE FROM notified WHERE clusterId LIKE :pattern")
    suspend fun forget(pattern: String)


    @Query("SELECT clusterId FROM notified WHERE notifiedAt >= :since")
    suspend fun recent(since: Long): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun mark(rows: List<NotifiedEntity>)

    @Query("DELETE FROM notified WHERE notifiedAt < :cutoff")
    suspend fun pruneOlderThan(cutoff: Long): Int
}

@Dao
interface FeedDao {

    @Query("SELECT * FROM feed ORDER BY position, name")
    fun observeAll(): Flow<List<FeedEntity>>

    @Query("SELECT * FROM feed ORDER BY position, name")
    suspend fun all(): List<FeedEntity>

    @Query("SELECT COUNT(*) FROM feed")
    suspend fun count(): Int

    @Upsert
    suspend fun upsert(feed: FeedEntity)

    @Upsert
    suspend fun upsertAll(feeds: List<FeedEntity>)

    @Query("UPDATE feed SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: String, enabled: Boolean)

    @Query("DELETE FROM feed WHERE builtIn = 1 AND id NOT IN (:shipped)")
    suspend fun deleteRetired(shipped: List<String>)

    @Query("UPDATE feed SET enabled = 0, categoryHint = NULL WHERE categoryHint IN (:topics)")
    suspend fun switchOffTopics(topics: Set<String>)

    /** Built-in feeds are protected here as well as in the UI. */
    @Query("DELETE FROM feed WHERE id = :id AND builtIn = 0")
    suspend fun deleteCustom(id: String): Int
}

@Dao
interface CalendarDao {

    @Query("SELECT * FROM calendar_event WHERE dateMillis >= :from ORDER BY dateMillis, symbol")
    fun observeFrom(from: Long): Flow<List<CalendarEventEntity>>

    @Query("SELECT * FROM calendar_event WHERE symbol = :symbol ORDER BY dateMillis")
    fun observeForSymbol(symbol: String): Flow<List<CalendarEventEntity>>

    @Query("SELECT * FROM calendar_event WHERE type = 'RESULTS'")
    fun observeResults(): Flow<List<CalendarEventEntity>>

    /**
     * Upsert rather than insert-ignore: an exchange revises a filing's wording in place,
     * and the row should follow. A *rescheduled* meeting is a different id, so it arrives
     * as a new row instead of silently replacing a date already relied on.
     */
    @Upsert
    suspend fun upsertAll(events: List<CalendarEventEntity>)

    @Query("SELECT * FROM calendar_event WHERE id IN (:ids)")
    suspend fun byIds(ids: List<String>): List<CalendarEventEntity>

    /** [upsertAll], keeping each notice's [CalendarEventEntity.seenAt] from when it was first stored. */
    @Transaction
    suspend fun store(events: List<CalendarEventEntity>) {
        val first = events.map { it.id }.chunked(500).flatMap { byIds(it) }.associate { it.id to it.seenAt }
        upsertAll(events.map { it.copy(seenAt = first[it.id] ?: it.seenAt) })
    }

    @Query("DELETE FROM calendar_event WHERE dateMillis < :cutoff")
    suspend fun pruneOlderThan(cutoff: Long): Int
}

/** The Desk log. Only the app's own rows are read, marked or pruned; older ones stay stored. */
@Dao
interface DeskDao {

    @Query("SELECT * FROM desk_message WHERE id LIKE '" + DeskNotices.PREFIX + "%' ORDER BY receivedAt DESC LIMIT :limit")
    fun observeRecent(limit: Int): Flow<List<DeskMessageEntity>>

    @Query("SELECT * FROM desk_message WHERE id LIKE '" + DeskNotices.PREFIX + "%' AND topic IN (:topics) ORDER BY receivedAt DESC LIMIT :limit")
    fun observeRecentOf(topics: List<String>, limit: Int): Flow<List<DeskMessageEntity>>

    @Query("SELECT COUNT(*) FROM desk_message WHERE read = 0 AND id LIKE '" + DeskNotices.PREFIX + "%'")
    fun observeUnreadCount(): Flow<Int>

    /** Ignore, not replace: a notice seen again must not clear its read flag. Returns -1 for those. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(messages: List<DeskMessageEntity>): List<Long>

    @Query("UPDATE desk_message SET read = 1 WHERE read = 0 AND id LIKE '" + DeskNotices.PREFIX + "%'")
    suspend fun markAllRead()

    @Query("DELETE FROM desk_message WHERE receivedAt < :cutoff AND id LIKE '" + DeskNotices.PREFIX + "%'")
    suspend fun pruneOlderThan(cutoff: Long): Int
}

@Dao
interface MuteDao {

    @Query("SELECT * FROM mute_rule ORDER BY kind, value")
    fun observeAll(): Flow<List<MuteRuleEntity>>

    @Query("SELECT * FROM mute_rule")
    suspend fun all(): List<MuteRuleEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun add(rule: MuteRuleEntity)

    /** Runs [block] as one transaction, with whatever it does through any DAO of this database. */
    @Transaction
    suspend fun inOneTransaction(block: suspend () -> Unit) = block()

    @Query("DELETE FROM mute_rule WHERE key = :key")
    suspend fun remove(key: String)
}

@Dao
interface SymbolAlertDao {

    @Query("SELECT * FROM symbol_alert")
    fun observeAll(): Flow<List<SymbolAlertEntity>>

    @Query("SELECT * FROM symbol_alert")
    suspend fun all(): List<SymbolAlertEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun set(entry: SymbolAlertEntity)

    /** [set] that leaves a level already there as it is. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun setMissing(entry: SymbolAlertEntity)

    @Query("DELETE FROM symbol_alert WHERE symbol = :symbol")
    suspend fun remove(symbol: String)
}

@Dao
interface PriceSampleDao {

    /**
     * IGNORE rather than REPLACE: two sources can report the same symbol in the same
     * second, and the first price recorded is as good as the second. Overwriting would
     * make the row a coin toss between the desk and the exchange.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(samples: List<PriceSampleEntity>)

    /**
     * In a transaction, as every read here long enough to need a second cursor window must be. Android runs
     * the query again for each window, so samples pruned in between left the second one without the row being
     * asked for, and that ended the app.
     */
    @Transaction
    @Query("SELECT * FROM price_sample WHERE atMillis >= :since ORDER BY atMillis")
    fun observeSince(since: Long): Flow<List<PriceSampleEntity>>

    @Query("DELETE FROM price_sample WHERE atMillis < :cutoff")
    suspend fun pruneOlderThan(cutoff: Long): Int
}

@Dao
interface VolumeSampleDao {

    /**
     * REPLACE, unlike the price samples: this is cumulative volume, so a later reading at
     * the same mark supersedes an earlier one rather than duplicating it.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(samples: List<VolumeSampleEntity>)

    @Query(
        "SELECT * FROM volume_sample WHERE bucket = :bucket AND sessionDay >= :sinceDay " +
            "ORDER BY sessionDay"
    )
    suspend fun atBucket(bucket: Int, sinceDay: Long): List<VolumeSampleEntity>

    /** Every mark for one symbol across recent sessions, for the session-shape curve. */
    @Query(
        "SELECT * FROM volume_sample WHERE symbol = :symbol AND sessionDay >= :sinceDay " +
            "ORDER BY sessionDay, bucket"
    )
    fun observeForSymbol(symbol: String, sinceDay: Long): Flow<List<VolumeSampleEntity>>

    @Query("DELETE FROM volume_sample WHERE sessionDay < :cutoffDay")
    suspend fun pruneBefore(cutoffDay: Long): Int
}

@Dao
interface ScreenResultDao {

    @Query("SELECT * FROM screen_result ORDER BY name")
    fun observeAll(): Flow<List<ScreenResultEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(screens: List<ScreenResultEntity>)

    @Query("DELETE FROM screen_result WHERE name = :name")
    suspend fun remove(name: String)

    @Query("DELETE FROM screen_result")
    suspend fun clear()

    @Query("DELETE FROM screen_result WHERE updatedAt < :cutoff")
    suspend fun pruneOlderThan(cutoff: Long): Int
}

@Dao
interface CandleDao {

    /**
     * Ordered oldest first, which every indicator assumes.
     *
     * Bounded, like the story queries: a year of daily bars is fine, but a day of
     * one-minute bars for a name the reader keeps reopening is several hundred rows and
     * the same cursor window applies here as anywhere else.
     */
    @Query(
        "SELECT * FROM candle WHERE symbol = :symbol AND interval = :interval " +
            "AND openTimeMillis >= :since ORDER BY openTimeMillis LIMIT :limit"
    )
    fun observeSeries(
        symbol: String,
        interval: String,
        since: Long,
        limit: Int = CANDLE_LIMIT,
    ): Flow<List<CandleEntity>>

    /**
     * One interval for many symbols at once, grouped by symbol and oldest first within it.
     *
     * For the scans, which read fifty or a hundred names together; a flow per name would
     * be a hundred queries re-run on every candle write.
     */
    @Query(
        "SELECT * FROM candle WHERE interval = :interval AND symbol IN (:symbols) " +
            "AND openTimeMillis >= :since ORDER BY symbol, openTimeMillis"
    )
    fun observeMany(symbols: List<String>, interval: String, since: Long): Flow<List<CandleEntity>>

    /** REPLACE: the bar still forming arrives again each time it is re-read. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(candles: List<CandleEntity>)

    /** Open times of bars that carry volume: the desk's, which an exchange bar must not replace. */
    @Query(
        "SELECT openTimeMillis FROM candle WHERE symbol = :symbol AND interval = :interval " +
            "AND openTimeMillis >= :since AND volume > 0"
    )
    suspend fun openTimesWithVolume(symbol: String, interval: String, since: Long): List<Long>

    @Query("SELECT MAX(openTimeMillis) FROM candle WHERE symbol = :symbol AND interval = :interval")
    suspend fun newestOpenTime(symbol: String, interval: String): Long?

    @Query("SELECT COUNT(*) FROM candle WHERE symbol = :symbol AND interval = :interval")
    suspend fun count(symbol: String, interval: String): Int

    @Query("DELETE FROM candle WHERE interval = :interval AND openTimeMillis < :cutoff")
    suspend fun pruneOlderThan(interval: String, cutoff: Long): Int
}

@Dao
interface ReaderDao {

    @Query("SELECT * FROM offline_article WHERE url = :url")
    suspend fun offline(url: String): OfflineArticleEntity?

    @Query("SELECT url FROM offline_article")
    fun observeOfflineUrls(): Flow<List<String>>

    @Upsert
    suspend fun keepOffline(article: OfflineArticleEntity)

    @Query("DELETE FROM offline_article WHERE url = :url")
    suspend fun dropOffline(url: String)

    @Query("SELECT * FROM reading_position WHERE url = :url")
    suspend fun position(url: String): ReadingPositionEntity?

    @Upsert
    suspend fun savePosition(position: ReadingPositionEntity)

    @Query("DELETE FROM reading_position WHERE updatedAt < :cutoff")
    suspend fun prunePositions(cutoff: Long): Int
}

@Dao
interface PriceAlertDao {

    @Query("SELECT * FROM price_alert ORDER BY triggeredAt IS NOT NULL, symbol, threshold")
    fun observeAll(): Flow<List<PriceAlertEntity>>

    @Query("SELECT * FROM price_alert WHERE symbol = :symbol ORDER BY triggeredAt IS NOT NULL, threshold")
    fun observeFor(symbol: String): Flow<List<PriceAlertEntity>>

    @Query("SELECT * FROM price_alert WHERE triggeredAt IS NULL")
    suspend fun armed(): List<PriceAlertEntity>

    @Insert
    suspend fun add(alert: PriceAlertEntity): Long

    /** Guarded on still being armed, so two pollers seeing the same cross fire it once. */
    @Query(
        "UPDATE price_alert SET triggeredAt = :at, triggeredPrice = :price " +
            "WHERE id = :id AND triggeredAt IS NULL"
    )
    suspend fun markTriggered(id: Long, at: Long, price: Double): Int

    @Query("DELETE FROM price_alert WHERE id = :id")
    suspend fun remove(id: Long)

    @Query("UPDATE price_alert SET triggeredAt = NULL, triggeredPrice = NULL WHERE id = :id")
    suspend fun rearm(id: Long)
}
