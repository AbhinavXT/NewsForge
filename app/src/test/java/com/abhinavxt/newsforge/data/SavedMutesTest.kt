package com.abhinavxt.newsforge.data

import com.abhinavxt.newsforge.core.backup.FeedBackup
import com.abhinavxt.newsforge.core.backup.MuteBackup
import com.abhinavxt.newsforge.data.db.MuteDao
import com.abhinavxt.newsforge.data.db.MuteRuleEntity
import com.abhinavxt.newsforge.data.net.BackupJson
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class SavedMutesTest {

    private class Mutes : MuteDao {
        val rows = LinkedHashMap<String, MuteRuleEntity>()
        var failOn: String? = null
        override fun observeAll(): Flow<List<MuteRuleEntity>> = flowOf(rows.values.toList())
        override suspend fun all() = rows.values.toList()
        override suspend fun add(rule: MuteRuleEntity) {
            check(rule.key != failOn) { "disk full" }
            rows.putIfAbsent(rule.key, rule)
        }
        /** Stands in for Room's rollback. */
        override suspend fun inOneTransaction(block: suspend () -> Unit) {
            val before = LinkedHashMap(rows)
            try {
                block()
            } catch (e: Exception) {
                rows.clear()
                rows.putAll(before)
                throw e
            }
        }
        override suspend fun remove(key: String) { rows.remove(key) }
    }

    private class Phone {
        val dao = Mutes()
        val mutes = SavedMutes(dao, clock = { 9L })

        fun mute(kind: String, value: String, addedAt: Long = 1L) = runBlocking {
            dao.add(MuteRuleEntity("$kind:${value.lowercase()}", kind, value, addedAt))
        }

        fun export() = runBlocking { mutes.export() }
        fun restore(raw: String) = runBlocking { mutes.restore(raw) }
    }

    private fun old() = Phone().apply {
        mute("SOURCE", "Mint", 2L)
        mute("SYMBOL", "BEL", 3L)
        mute("KEYWORD", "penny stock", 4L)
    }

    @Test
    fun `an empty phone gets every mute as it was`() {
        val new = Phone()

        assertEquals(MuteRestore(added = 3), new.restore(old().export()))

        assertEquals(old().dao.rows.toMap(), new.dao.rows.toMap())
    }

    @Test
    fun `the phone's row is kept for a mute on both and nothing is deleted`() {
        val new = Phone().apply {
            mute("SOURCE", "MINT", 7L)
            mute("SYMBOL", "ITC", 8L)
        }

        assertEquals(MuteRestore(added = 2), new.restore(old().export()))

        assertEquals("MINT", new.dao.rows.getValue("SOURCE:mint").value)
        assertEquals(7L, new.dao.rows.getValue("SOURCE:mint").addedAt)
        assertEquals(4, new.dao.rows.size)
        assertEquals(MuteRestore(), new.restore(old().export()))
    }

    @Test
    fun `lines for one rule are merged and unreadable lines are passed over`() {
        val new = Phone()

        assertEquals(MuteRestore(added = 2), new.restore("SYMBOL\tBEL\t1\nSYMBOL\t bel \t2\textra\nSOURCE\tbel\n\nSYMBOL\t\t3\nSYMBOL"))

        assertEquals(setOf("SYMBOL:bel", "SOURCE:bel"), new.dao.rows.keys)
        assertEquals(1L, new.dao.rows.getValue("SYMBOL:bel").addedAt)
        assertEquals("a line with no time takes the restore's", 9L, new.dao.rows.getValue("SOURCE:bel").addedAt)
    }

    @Test
    fun `a kind from a newer build is skipped and named`() {
        val new = Phone()

        assertEquals(
            MuteRestore(added = 1, unknownKinds = listOf("AUTHOR", "SECTOR")),
            new.restore("SECTOR\tbanks\t1\nAUTHOR\ta\t1\nSECTOR\tauto\t1\nSYMBOL\tBEL\t1"),
        )

        assertEquals(setOf("SYMBOL:bel"), new.dao.rows.keys)
    }

    @Test
    fun `a phrase with separators in it comes back whole`() {
        val phrase = "a\tb\nc\r\\n d\\"
        val new = Phone()

        new.restore(Phone().apply { mute("KEYWORD", phrase) }.export())

        assertEquals(listOf(phrase), new.dao.rows.values.map { it.value })
    }

    @Test
    fun `mutes past the cap are left out and stay out`() {
        val cap = MuteBackup.MAX_MUTES
        val file = (1..cap + 2).joinToString("\n") { "KEYWORD\tw$it\t1" }
        val new = Phone()

        assertEquals(MuteRestore(added = cap, leftOut = 2), new.restore(file))
        assertEquals(MuteRestore(leftOut = 2), new.restore(file))
        assertEquals(cap, new.dao.rows.size)
    }

    @Test
    fun `the file carries them beside the books and an older file restores as before`() {
        val raw = old().export()
        val file = BackupJson.encode(emptyList(), "2026-12-28", mapOf(MuteBackup.NAME to raw))

        assertEquals(raw, BackupJson.books(file)[MuteBackup.NAME])
        // An older reader takes this version and passes over a name it does not know.
        assertEquals(2, FeedBackup.VERSION)

        val before = BackupJson.encode(emptyList(), "2026-12-01", mapOf("journal" to ""))
        assertNull(BackupJson.books(before)[MuteBackup.NAME])
        val new = Phone().apply { mute("SYMBOL", "ITC") }
        assertEquals(MuteRestore(), new.restore(BackupJson.books(before)[MuteBackup.NAME].orEmpty()))
        assertEquals(setOf("SYMBOL:itc"), new.dao.rows.keys)
    }

    @Test
    fun `a restore that fails part way leaves the phone as it was`() {
        val new = Phone().apply {
            mute("SYMBOL", "ITC")
            dao.failOn = "SOURCE:mint"
        }

        assertThrows(IllegalStateException::class.java) { new.restore(old().export()) }

        assertEquals(setOf("SYMBOL:itc"), new.dao.rows.keys)
    }

    @Test
    fun `a restore says what it added, left out and skipped`() {
        fun note(mutes: MuteRestore) = TradeBooks.restoredNote(0, 0, mutes = mutes)

        assertEquals("", note(MuteRestore()))
        assertEquals(". Mutes added: 3", note(MuteRestore(added = 3)))
        assertEquals(
            ". Mutes added: 2000. Mutes left out: 4 (a file brings at most 2000). Mutes skipped, of kinds this version does not know: SECTOR",
            note(MuteRestore(added = 2000, leftOut = 4, unknownKinds = listOf("SECTOR"))),
        )
    }
}
