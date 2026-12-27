package com.abhinavxt.newsforge.data

import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.scan.ScanTable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ColumnChoicesTest {

    private val disk = HashMap<String, Any?>()
    private var full = false

    /** As Android's: a commit that fails has still changed the copy in memory. */
    private fun choices(values: MutableMap<String, Any?> = disk): ColumnChoices {
        val inner = FakePreferences(values)
        return ColumnChoices(object : SharedPreferences by inner {
            override fun edit(): SharedPreferences.Editor {
                val editor = inner.edit()
                return object : SharedPreferences.Editor by editor {
                    override fun putString(key: String, value: String?) = apply { editor.putString(key, value) }
                    override fun commit() = !full
                }
            }
        })
    }

    @Test fun `a new reader has price columns, cards and no figures of their own`() {
        val now = choices().choices.value
        assertEquals(ColumnChoices.DEFAULT_COLUMNS, now.columns)
        assertEquals(ColumnChoices.DEFAULT_COLUMNS, ScanTable.columns(now.columns).map { it.word })
        assertEquals(ColumnChoices.Choices(now.columns, null, false, false, null), now)
    }

    @Test fun `every change outlives a restart, in order and at most eight`() {
        val store = choices()
        val words = listOf("pe", "close", "roe", "rsi", "mcap", "roce", "pb", "ret", "volume", "adx", "cci")
        assertTrue(store.setColumns(words))
        assertTrue(store.setSort("roe", true))
        assertTrue(store.setTable(true))
        assertTrue(store.setFigures(listOf("pe", "close")))
        val again = choices().choices.value
        assertEquals(listOf("pe", "roe", "rsi", "mcap", "roce", "pb", "ret", "volume"), again.columns)
        assertEquals(ColumnChoices.Choices(again.columns, "roe", true, true, listOf("pe", "close")), again)
        store.setColumns(emptyList())
        store.setFigures(null)
        assertEquals(emptyList<String>(), choices().choices.value.columns)
        assertNull(choices().choices.value.figures)
    }

    @Test fun `what a newer version wrote is kept and not shown`() {
        disk["choices"] = "columns=pe,newword,roe\nsort=newword desc\nwidths=1,2\nnot a line"
        val store = choices()
        assertEquals(listOf("pe", "roe"), store.choices.value.columns)
        assertNull(store.choices.value.sort)
        store.setColumns(listOf("rsi"))
        store.setTable(true)
        assertEquals(listOf("columns=rsi,newword", "sort=newword desc", "widths=1,2", "not a line", "view=table"), store.export().lines())
    }

    @Test fun `two writers at once lose nothing`() {
        // Slow to read, so that an unguarded read and write would cross.
        val inner = FakePreferences(disk)
        val store = ColumnChoices(object : SharedPreferences by inner {
            override fun getString(key: String, def: String?) = inner.getString(key, def).also { Thread.sleep(2) }
        })
        // One change each, so that a lost one is not put right by the next.
        repeat(5) {
            disk.clear()
            val writers = listOf(Thread { store.setTable(true) }, Thread { store.setFigures(listOf("pb")) })
            writers.forEach { it.start() }
            writers.forEach { it.join() }
            val now = ColumnChoices(FakePreferences(disk)).choices.value
            assertEquals(true to listOf("pb"), now.table to now.figures)
        }
    }

    @Test fun `damaged stored data neither crashes nor hides what can be read`() {
        disk["choices"] = "columns=pe\n\u0000\u0001junk\n=\n==x\nsort=\nview=maybe\nfigures=,,,\ncolumns\nview"
        val store = choices()
        assertEquals(ColumnChoices.Choices(listOf("pe"), null, false, false, null), store.choices.value)
        assertTrue(store.setTable(true))
        assertEquals(listOf("pe"), choices().choices.value.columns)
        assertTrue("columns" in store.export().lines())
        assertEquals(0, choices(HashMap()).restore("junk\ncolumns"))
    }

    @Test fun `a failed write is told and changes nothing`() {
        val store = choices()
        store.setColumns(listOf("pe"))
        full = true
        assertFalse(store.setColumns(listOf("roe")))
        assertEquals(listOf("pe"), store.choices.value.columns)
        assertEquals("columns=pe", disk["choices"])
    }

    @Test fun `a restore adds what is missing and the phone's own choice wins`() {
        val old = choices(HashMap())
        old.setColumns(listOf("roe"))
        old.setTable(true)
        old.setFigures(listOf("pb"))
        val store = choices()
        store.setColumns(listOf("pe"))
        assertEquals(2, store.restore(old.export()))
        assertEquals(ColumnChoices.Choices(listOf("pe"), null, false, true, listOf("pb")), store.choices.value)
        assertEquals(0, store.restore(old.export()))
        assertEquals(0, store.restore(""))
        val fresh = choices(HashMap())
        fresh.restore(store.export())
        assertEquals(store.choices.value, fresh.choices.value)
    }
}
