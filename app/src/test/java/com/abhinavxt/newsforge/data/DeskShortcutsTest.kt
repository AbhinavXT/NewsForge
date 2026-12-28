package com.abhinavxt.newsforge.data

import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.desk.DeskPins
import com.abhinavxt.newsforge.core.desk.DeskSchedule
import com.abhinavxt.newsforge.core.desk.DeskShortcutList
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DeskShortcutsTest {

    private val values = HashMap<String, Any?>()

    private fun store() = DeskShortcuts(FakePreferences(values))

    private fun DeskShortcuts.pin(vararg lines: String) = update { it.copy(pins = lines.fold(it.pins, DeskPins::add)) }

    private fun backup(vararg pins: Any) = JSONObject().put("pins", JSONArray(pins.toList())).toString()

    @Test fun `pins and their order are there after a reload`() {
        val first = store()
        assertTrue(first.pin("portfolio", "price BEL"))
        assertTrue(first.update { it.copy(pins = DeskPins.move(it.pins, 1, -1)) })
        assertEquals(listOf("price BEL", "portfolio"), store().state.value.pins)
    }

    @Test fun `schedules are kept in the stored JSON`() {
        val list = DeskShortcutList(listOf("news"), listOf(DeskSchedule("a", "preopen", 550, on = false)))
        store().update { list }
        assertEquals(list, store().state.value)
    }

    @Test fun `JSON that does not read gives an empty list`() {
        for (raw in listOf("not json", "[1,2]", "")) {
            values["shortcuts"] = raw
            assertEquals(raw, DeskShortcutList(), store().state.value)
        }
    }

    @Test fun `a save that fails says so and changes nothing`() {
        val real = FakePreferences(values)
        var broken = false
        val failing = object : SharedPreferences by real {
            override fun edit(): SharedPreferences.Editor {
                val editor = real.edit()
                return object : SharedPreferences.Editor by editor {
                    override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { editor.putString(key, value) }
                    override fun commit() = !broken
                }
            }
        }
        val shortcuts = DeskShortcuts(failing)
        shortcuts.pin("news")
        broken = true
        assertFalse(shortcuts.pin("portfolio"))
        assertEquals(listOf("news"), shortcuts.state.value.pins)
        assertEquals(listOf("news"), store().state.value.pins)
    }

    @Test fun `a restore adds after the phone's pins, removing and repeating none`() {
        val old = store().apply { pin("price BEL", "portfolio", "news") }.export()
        values.clear()
        val phone = store().apply { pin("help", "portfolio") }
        assertEquals(2, phone.restore(old))
        assertEquals(listOf("help", "portfolio", "price BEL", "news"), phone.state.value.pins)
        assertEquals(0, phone.restore(old))
    }

    @Test fun `a restore refuses bad entries`() {
        val phone = store()
        val raw = backup("  news ", "", "  ", "a\nb", "x".repeat(DeskPins.MAX_LENGTH + 1), 7, JSONObject(), "news", "help")
        assertEquals(2, phone.restore(raw))
        assertEquals(listOf("news", "help"), phone.state.value.pins)
        assertEquals(0, phone.restore("not json"))
        assertEquals(listOf("news", "help"), phone.state.value.pins)
    }

    @Test fun `a restore keeps to the limit`() {
        val phone = store().apply { pin("help") }
        assertEquals(DeskPins.MAX - 1, phone.restore(backup(*(1..20).map { "price S$it" }.toTypedArray())))
        assertEquals(DeskPins.MAX, phone.state.value.pins.size)
        assertEquals("help", phone.state.value.pins.first())
    }

    @Test fun `a restore leaves schedules out`() {
        val old = store().apply { update { DeskShortcutList(schedules = listOf(DeskSchedule("a", "preopen", 550))) } }.export()
        values.clear()
        val phone = store()
        assertEquals(0, phone.restore(old))
        assertEquals(DeskShortcutList(), phone.state.value)
    }
}
