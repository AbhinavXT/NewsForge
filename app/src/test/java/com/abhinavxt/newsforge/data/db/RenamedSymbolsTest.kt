package com.abhinavxt.newsforge.data.db

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.util.Locale

/** The start-up rename on a real SQLite, with the tables of the newest exported schema. */
class RenamedSymbolsTest {

    private val connection: Connection = DriverManager.getConnection("jdbc:sqlite::memory:")
    private val db = JdbcDb(connection)

    init {
        val file = File("schemas/com.abhinavxt.newsforge.data.db.NewsForgeDatabase")
            .listFiles()!!.maxBy { it.name.removeSuffix(".json").toInt() }
        val entities = JSONObject(file.readText()).getJSONObject("database").getJSONArray("entities")
        for (i in 0 until entities.length()) {
            val entity = entities.getJSONObject(i)
            val name = entity.getString("tableName")
            fun sql(text: String) = db.exec(text.replace("\${TABLE_NAME}", name))
            sql(entity.getString("createSql"))
            val indices = entity.optJSONArray("indices")
            for (j in 0 until (indices?.length() ?: 0)) sql(indices!!.getJSONObject(j).getString("createSql"))
            val triggers = entity.optJSONArray("contentSyncTriggers")
            for (j in 0 until (triggers?.length() ?: 0)) sql(triggers!!.getString(j))
        }
        db.exec("PRAGMA foreign_keys=ON")
    }

    @After
    fun close() = connection.close()

    private val checked = mutableListOf<Long>()

    private fun run() = RenamedSymbols.run(db) { checked += it }

    private fun follow(symbol: String, tier: String, source: String = "MANUAL", weight: Double? = null, addedAt: Long = 1) =
        db.exec("INSERT INTO watchlist (symbol, source, addedAt, tier, weight) VALUES (?, ?, ?, ?, ?)", symbol, source, addedAt, tier, weight)

    private fun level(symbol: String, level: String, at: Long) =
        db.exec("INSERT INTO symbol_alert (symbol, level, updatedAt) VALUES (?, ?, ?)", symbol, level, at)

    private fun priceAlert(id: Long, symbol: String, level: Double, firedAt: Long? = null) = db.exec(
        "INSERT INTO price_alert (id, symbol, kind, threshold, createdAt, triggeredAt) VALUES (?, ?, 'ABOVE', ?, 1, ?)",
        id, symbol, level, firedAt,
    )

    private fun story(id: String, vararg symbols: String) {
        db.exec(
            "INSERT INTO article (id, clusterId, feedId, feedKind, title, link, canonicalUrl, sourceName, category, tier, " +
                "publishedAt, fetchedAt, hadPublishedDate, tokens, symbols, sectors, `read`, saved) " +
                "VALUES (?, ?, 'f', 'RSS', 'Zomato results', 'l', 'l', 's', 'RESULTS', 'PRESS', 1, 1, 1, '', ?, '', 1, 1)",
            id, id, symbols.joinToString(" "),
        )
        symbols.forEach { db.exec("INSERT INTO article_symbol (articleId, symbol) VALUES (?, ?)", id, it) }
    }

    private fun mute(value: String, kind: String = "SYMBOL", at: Long = 5) = db.exec(
        "INSERT INTO mute_rule (`key`, kind, value, addedAt) VALUES (?, ?, ?, ?)", "$kind:${value.lowercase()}", kind, value, at,
    )

    private fun rows(sql: String) = db.exact(sql).map { row -> row.joinToString("|") { it.orEmpty() } }

    private fun everything() = listOf("watchlist", "symbol_alert", "price_alert", "article_symbol", "article", "mute_rule")
        .associateWith { rows("SELECT * FROM $it ORDER BY 1, 2") }

    private fun seed() {
        follow("ZOMATO", "HOLDING")
        follow("LTIM", "WATCHING", source = "DESK", weight = 4.0)
        follow("TCS", "WATCHING")
        level("LTIM", "ALL", 3)
        priceAlert(1, "TATAMOTORS", 900.0)
        priceAlert(2, "ZOMATO", 300.0, firedAt = 9)
        story("a", "ZOMATO", "TCS")
        story("b", "TATAMOTORS", "TMPV")
        mute("LTIM")
        mute("zomato", kind = "KEYWORD")
    }

    @Test
    fun everythingStoredMovesToTheNewSymbols() {
        seed()
        run()
        assertEquals(listOf("ETERNAL|MANUAL|HOLDING|", "LTM|DESK|WATCHING|4.0", "TCS|MANUAL|WATCHING|"),
            rows("SELECT symbol, source, tier, weight FROM watchlist ORDER BY symbol"))
        assertEquals(listOf("LTM|ALL|3"), rows("SELECT * FROM symbol_alert"))
        assertEquals(listOf("1|TMPV|900.0|", "2|ETERNAL|300.0|9"), rows("SELECT id, symbol, threshold, triggeredAt FROM price_alert ORDER BY id"))
        assertEquals(listOf(1L), checked)
        assertEquals(listOf("a|ETERNAL", "a|TCS", "b|TMPV"), rows("SELECT * FROM article_symbol ORDER BY articleId, symbol"))
        // The story's own marks are untouched, and its search entry is still there.
        assertEquals(listOf("a|ETERNAL TCS|1|1", "b|TMPV|1|1"), rows("SELECT id, symbols, `read`, saved FROM article ORDER BY id"))
        assertEquals(listOf("2"), rows("SELECT COUNT(*) FROM article_fts WHERE article_fts MATCH 'zomato'"))
        // A word muted is not a ticker.
        assertEquals(listOf("KEYWORD:zomato|KEYWORD|zomato", "SYMBOL:ltm|SYMBOL|LTM"), rows("SELECT `key`, kind, value FROM mute_rule ORDER BY 1"))
    }

    @Test
    fun aFollowUnderBothNamesKeepsTheStrongerTier() {
        follow("ZOMATO", "LEVERAGED", addedAt = 1)
        follow("ETERNAL", "WATCHING", addedAt = 2)
        follow("LTIM", "WATCHING", source = "DESK", weight = 3.0)
        follow("LTM", "HOLDING", source = "DESK")
        follow("TATAMOTORS", "HOLDING")
        follow("TMPV", "WATCHING", source = "DESK")
        run()
        assertEquals(
            listOf("ETERNAL|MANUAL|LEVERAGED|2|", "LTM|DESK|HOLDING|1|3.0", "TMPV|DESK|WATCHING|1|", "TMPV|MANUAL|HOLDING|1|"),
            rows("SELECT symbol, source, tier, addedAt, weight FROM watchlist ORDER BY symbol, source"),
        )
    }

    @Test
    fun aWeightCarriedToTheOtherRowKeepsEveryDigit() {
        follow("ZOMATO", "WATCHING", source = "DESK", weight = 12.345678901234)
        follow("ETERNAL", "HOLDING", source = "DESK")
        follow("LTIM", "WATCHING", source = "DESK", weight = 98.765432109876)
        run()
        assertEquals(
            listOf("ETERNAL|12.345678901234", "LTM|98.765432109876"),
            rows("SELECT symbol, weight FROM watchlist ORDER BY symbol"),
        )
    }

    @Test
    fun theAlertLevelChosenLastStands() {
        level("ZOMATO", "ALL", 9)
        level("ETERNAL", "MUTED", 2)
        level("LTIM", "ALL", 1)
        level("LTM", "MUTED", 2)
        run()
        assertEquals(listOf("ETERNAL|ALL|9", "LTM|MUTED|2"), rows("SELECT * FROM symbol_alert ORDER BY symbol"))
    }

    @Test
    fun priceAlertsUnderBothNamesAreAllKept() {
        priceAlert(1, "ZOMATO", 300.0)
        priceAlert(2, "ETERNAL", 300.0)
        run()
        assertEquals(listOf("1|ETERNAL", "2|ETERNAL"), rows("SELECT id, symbol FROM price_alert ORDER BY id"))
        assertTrue(checked.isEmpty())
    }

    @Test
    fun storiesAndMutesUnderBothNamesBecomeOne() {
        story("a", "ZOMATO", "ETERNAL")
        mute("ZOMATO", at = 1)
        mute("ETERNAL", at = 2)
        run()
        assertEquals(listOf("a|ETERNAL"), rows("SELECT * FROM article_symbol"))
        assertEquals(listOf("ETERNAL"), rows("SELECT symbols FROM article"))
        assertEquals(listOf("SYMBOL:eternal|SYMBOL|ETERNAL|2"), rows("SELECT * FROM mute_rule"))
    }

    @Test
    fun aSecondRunWritesNothing() {
        seed()
        run()
        val after = everything()
        val writes = db.writes
        checked.clear()
        run()
        assertEquals(after, everything())
        assertEquals(writes, db.writes)
        assertTrue(checked.isEmpty())
    }

    @Test
    fun aFailureHalfWayChangesNothingAndTheNextStartDoesIt() {
        seed()
        val before = everything()
        db.failOn = "DELETE FROM mute_rule"
        val warned = mutableListOf<String>()
        RenamedSymbols.runSafely(db, { checked += it }, warned::add)
        assertEquals(before, everything())
        assertEquals(listOf("IllegalStateException"), warned)
        db.failOn = null
        run()
        assertEquals(listOf("ETERNAL", "LTM", "TCS"), rows("SELECT symbol FROM watchlist ORDER BY symbol"))
    }

    @Test
    fun alertsThatCannotBeMarkedAreNotRenamed() {
        seed()
        val before = everything()
        RenamedSymbols.runSafely(db, { error("disk full") }, {})
        assertEquals(before, everything())
    }

    private class JdbcDb(private val connection: Connection) : RenameDb {
        var writes = 0
        var failOn: String? = null

        private fun statement(sql: String, args: Array<out Any?>): PreparedStatement =
            connection.prepareStatement(sql).apply { args.forEachIndexed { i, arg -> setObject(i + 1, arg) } }

        /** As Android's cursor reads: a REAL as a string keeps six figures only. */
        override fun query(sql: String, vararg args: Any?): List<List<String?>> = read(sql, args) { result, column ->
            (result.getObject(column) as? Double)?.let { "%.6g".format(Locale.US, it) } ?: result.getString(column)
        }

        fun exact(sql: String): List<List<String?>> = read(sql, emptyArray()) { result, column -> result.getString(column) }

        private fun read(sql: String, args: Array<out Any?>, value: (ResultSet, Int) -> String?): List<List<String?>> =
            statement(sql, args).use { statement ->
                statement.executeQuery().use { result ->
                    buildList { while (result.next()) add(List(result.metaData.columnCount) { value(result, it + 1) }) }
                }
            }

        override fun exec(sql: String, vararg args: Any?) {
            check(failOn?.let { it in sql } != true) { "Asked to fail" }
            writes++
            statement(sql, args).use { it.execute() }
        }

        override fun transaction(block: () -> Unit) {
            connection.autoCommit = false
            try {
                block()
                connection.commit()
            } catch (e: Exception) {
                connection.rollback()
                throw e
            } finally {
                connection.autoCommit = true
            }
        }
    }
}
