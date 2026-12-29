package com.abhinavxt.newsforge.data.db

import android.util.Log
import androidx.sqlite.db.SupportSQLiteDatabase
import com.abhinavxt.newsforge.core.mute.MuteKind
import com.abhinavxt.newsforge.core.mute.MuteRule
import com.abhinavxt.newsforge.core.notify.WatchTier
import com.abhinavxt.newsforge.core.tag.SymbolRenames
import java.util.Locale

/** The little of a database [RenamedSymbols] needs, so that its SQL is tested on the JVM. */
interface RenameDb {
    fun query(sql: String, vararg args: Any?): List<List<String?>>
    fun exec(sql: String, vararg args: Any?)

    /** All of [block]'s writes, or none when it throws. */
    fun transaction(block: () -> Unit)
}

/**
 * Moves what the reader stored under a renamed share's old symbol to the one that trades now:
 * follows, alert levels, price alerts, mutes, and the tags on stored stories. No schema change.
 *
 * Run on every opening of the database, before any query sees it. A run with nothing old left
 * writes nothing.
 */
object RenamedSymbols {

    private val old = SymbolRenames.OLD_TO_NEW.keys.toList()
    private val marks = old.joinToString(",") { "?" }

    /** The one rename whose price levels may mean another company's price: the share was split up. */
    private const val SPLIT = "TATAMOTORS"

    /** A failure leaves everything as it was, for the next start to try again. */
    fun runSafely(db: RenameDb, checkLevels: (List<Long>) -> Unit, warn: (String) -> Unit = { Log.w("RenamedSymbols", it) }) {
        try {
            run(db, checkLevels)
        } catch (e: Exception) {
            // The kind only: a message could name a stock the reader follows.
            warn(e.javaClass.simpleName)
        }
    }

    /**
     * @param checkLevels given the price alerts set on a share that has since split, before they
     *   are renamed; if it throws, nothing is changed.
     */
    fun run(db: RenameDb, checkLevels: (List<Long>) -> Unit) {
        if (!anyOld(db)) return
        db.transaction {
            follows(db)
            alertLevels(db)
            priceAlerts(db, checkLevels)
            stories(db)
            mutes(db)
        }
    }

    private fun anyOld(db: RenameDb): Boolean =
        listOf("watchlist", "symbol_alert", "price_alert", "article_symbol").any { table ->
            db.query("SELECT 1 FROM $table WHERE symbol IN ($marks) LIMIT 1", *old.toTypedArray()).isNotEmpty()
        } || oldMutes(db).isNotEmpty()

    /** A follow under both names becomes the new name's row at the stronger of the two tiers. */
    private fun follows(db: RenameDb) {
        val rows = db.query("SELECT symbol, source, tier FROM watchlist WHERE symbol IN ($marks)", *old.toTypedArray())
        for ((symbol, source, tier) in rows) {
            val now = SymbolRenames.current(symbol!!)
            val there = db.query("SELECT tier FROM watchlist WHERE symbol = ? AND source = ?", now, source).firstOrNull()
            if (there == null) {
                db.exec("UPDATE watchlist SET symbol = ? WHERE symbol = ? AND source = ?", now, symbol, source)
            } else {
                // The weight is copied inside SQL: read as a string it loses digits.
                db.exec(
                    "UPDATE watchlist SET tier = ?, " +
                        "weight = COALESCE(weight, (SELECT weight FROM watchlist WHERE symbol = ? AND source = ?)) " +
                        "WHERE symbol = ? AND source = ?",
                    stronger(there[0]!!, tier!!), symbol, source, now, source,
                )
                db.exec("DELETE FROM watchlist WHERE symbol = ? AND source = ?", symbol, source)
            }
        }
    }

    private fun stronger(kept: String, other: String): String {
        fun order(name: String) = WatchTier.entries.firstOrNull { it.name == name }?.order ?: -1
        return if (order(other) > order(kept)) other else kept
    }

    /** Where both names have a level, the one chosen last stands. */
    private fun alertLevels(db: RenameDb) {
        val rows = db.query("SELECT symbol, level, updatedAt FROM symbol_alert WHERE symbol IN ($marks)", *old.toTypedArray())
        for ((symbol, level, updatedAt) in rows) {
            val now = SymbolRenames.current(symbol!!)
            val there = db.query("SELECT updatedAt FROM symbol_alert WHERE symbol = ?", now).firstOrNull()
            if (there == null) {
                db.exec("UPDATE symbol_alert SET symbol = ? WHERE symbol = ?", now, symbol)
            } else {
                if (updatedAt!!.toLong() > there[0]!!.toLong()) {
                    db.exec("UPDATE symbol_alert SET level = ?, updatedAt = ? WHERE symbol = ?", level, updatedAt.toLong(), now)
                }
                db.exec("DELETE FROM symbol_alert WHERE symbol = ?", symbol)
            }
        }
    }

    /** Each alert keeps its row, level and state. */
    private fun priceAlerts(db: RenameDb, checkLevels: (List<Long>) -> Unit) {
        val split = db.query("SELECT id FROM price_alert WHERE symbol = ?", SPLIT).map { it[0]!!.toLong() }
        if (split.isNotEmpty()) checkLevels(split)
        for (symbol in old) db.exec("UPDATE price_alert SET symbol = ? WHERE symbol = ?", SymbolRenames.current(symbol), symbol)
    }

    private fun stories(db: RenameDb) {
        // Found through the indexed tags, so a start with nothing to do never reads the stories.
        val rows = db.query(
            "SELECT id, symbols FROM article WHERE id IN (SELECT articleId FROM article_symbol WHERE symbol IN ($marks))",
            *old.toTypedArray(),
        )
        for ((id, symbols) in rows) {
            val now = SymbolRenames.current(symbols.orEmpty().split(' ').filter { it.isNotEmpty() })
            db.exec("UPDATE article SET symbols = ? WHERE id = ?", now.joinToString(" "), id)
        }
        for (symbol in old) {
            db.exec(
                "INSERT OR IGNORE INTO article_symbol (articleId, symbol) SELECT articleId, ? FROM article_symbol WHERE symbol = ?",
                SymbolRenames.current(symbol), symbol,
            )
            db.exec("DELETE FROM article_symbol WHERE symbol = ?", symbol)
        }
    }

    /** Key, value and time of the ticker mutes that name an old symbol. */
    private fun oldMutes(db: RenameDb): List<List<String?>> =
        db.query("SELECT `key`, value, addedAt FROM mute_rule WHERE kind = ?", MuteKind.SYMBOL.name)
            .filter { SymbolRenames.isOld(it[1]!!.trim().uppercase(Locale.US)) }

    private fun mutes(db: RenameDb) {
        for ((key, value, addedAt) in oldMutes(db)) {
            val now = SymbolRenames.current(value!!.trim().uppercase(Locale.US))
            db.exec(
                "INSERT OR IGNORE INTO mute_rule (`key`, kind, value, addedAt) VALUES (?, ?, ?, ?)",
                MuteRule(MuteKind.SYMBOL, now).key, MuteKind.SYMBOL.name, now, addedAt!!.toLong(),
            )
            db.exec("DELETE FROM mute_rule WHERE `key` = ?", key)
        }
    }
}

/** [RenameDb] on the database Room has open. */
internal class OpenRenameDb(private val db: SupportSQLiteDatabase) : RenameDb {

    override fun query(sql: String, vararg args: Any?): List<List<String?>> = db.query(sql, args).use { cursor ->
        buildList {
            while (cursor.moveToNext()) add(List(cursor.columnCount) { cursor.getString(it) })
        }
    }

    override fun exec(sql: String, vararg args: Any?) = db.execSQL(sql, args)

    override fun transaction(block: () -> Unit) {
        db.beginTransaction()
        try {
            block()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }
}
