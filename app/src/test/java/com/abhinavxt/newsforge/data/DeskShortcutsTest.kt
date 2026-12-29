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

    // Android reads the hole in ",," as an entry that `get` throws at and `opt` returns null for. The JVM's
    // org.json refuses the whole text, so this shows only that neither it nor a written null throws.
    @Test fun `a hole or a null in a backup's list never stops a restore`() {
        val phone = store()
        assertEquals(0, phone.restore("""{"pins":["news",,"help"]}"""))
        assertEquals(2, phone.restore("""{"pins":["news",null,"help"]}"""))
        assertEquals(listOf("news", "help"), phone.state.value.pins)
    }

    @Test fun `a restore of any text answers none`() {
        val phone = store()
        for (raw in listOf("", "not json", "[", "null", """{"pins":"news"}""", """{"pins":[[[""", "{\"pins\":" + "[".repeat(100_000))) {
            assertEquals(raw.take(40), 0, phone.restore(raw))
        }
    }

    private fun written() = JSONObject(values["shortcuts"] as String)

    @Test fun `a schedule without on is on`() {
        values["shortcuts"] = """{"schedules":[{"id":"a","line":"preopen","minute":550}]}"""
        assertEquals(listOf(DeskSchedule("a", "preopen", 550)), store().state.value.schedules)
    }

    @Test fun `what does not read is written back as it was`() {
        values["shortcuts"] = """{"pins":["news",7,{"x":1}],"later":{"y":2},""" +
            """"schedules":[{"id":"a","line":"preopen","minute":550,"days":"mon"},{"id":"b"},{"id":"c","line":"help","minute":1,"on":"maybe"},5]}"""
        val shortcuts = store()
        assertEquals(listOf("a"), shortcuts.state.value.schedules.map { it.id })
        assertTrue(shortcuts.pin("help"))
        val json = written()
        assertEquals("""["news","help",7,{"x":1}]""", json.getJSONArray("pins").toString())
        assertEquals(2, json.getJSONObject("later").getInt("y"))
        val schedules = json.getJSONArray("schedules")
        assertEquals(4, schedules.length())
        assertEquals("mon", schedules.getJSONObject(0).getString("days"))
        assertEquals("b", schedules.getJSONObject(1).getString("id"))
        assertEquals("maybe", schedules.getJSONObject(2).getString("on"))
        assertEquals(5, schedules.getInt(3))
        assertFalse("shortcuts_unread" in values)
    }

    @Test fun `text that cannot be read is copied before it is written over`() {
        for (raw in listOf("not json", """{"pins":"news"}""")) {
            values.clear()
            values["shortcuts"] = raw
            val shortcuts = store()
            assertEquals(null, values["shortcuts_unread"])
            shortcuts.pin("help")
            assertEquals(raw, values["shortcuts_unread"])
            shortcuts.pin("news")
            assertEquals(raw, values["shortcuts_unread"])
        }
    }

    @Test fun `a restore adds schedules under new ids, and only those not there`() {
        val old = store().apply { update { DeskShortcutList(schedules = listOf(DeskSchedule("a", "preopen", 550, on = false))) } }.export()
        values.clear()
        val phone = store()
        assertEquals(1, phone.restore(old))
        val restored = phone.state.value.schedules.single()
        assertEquals(DeskSchedule(restored.id, "preopen", 550, on = false), restored)
        assertTrue(restored.id != "a")
        assertEquals(0, phone.restore(old))
    }

    @Test fun `a restore refuses a schedule that may not run`() {
        val phone = store()
        val entries = listOf(
            "follow BEL" to 1, "paper stats" to 1, "batch supertrend" to 1, "what" to 1, "" to 1, "news\nhelp" to 1,
            "news" to -1, "news" to 1440,
        ).map { (line, minute) -> JSONObject().put("id", "a").put("line", line).put("minute", minute) }
        assertEquals(0, phone.restore(JSONObject().put("schedules", JSONArray(entries + listOf(7, "x"))).toString()))
        assertEquals(DeskShortcutList(), phone.state.value)
    }

    @Test fun `a damaged schedule on the phone is kept and does not stop the others`() {
        values["shortcuts"] = """{"schedules":[{"id":"z","line":"follow BEL","minute":9999},{"id":"b"}]}"""
        val phone = store()
        assertEquals(1, phone.restore("""{"schedules":[{"id":"a","line":"preopen","minute":550}]}"""))
        assertEquals(3, written().getJSONArray("schedules").length())
    }

    @Test fun `what was done is remembered after a reload and is not exported`() {
        val first = store()
        assertEquals(null, first.done("a"))
        first.markDone("a", 123)
        assertEquals(123L, store().done("a"))
        assertFalse("123" in first.export())
    }
}
