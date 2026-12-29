package com.abhinavxt.newsforge.ui.desk

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import com.abhinavxt.newsforge.core.desk.AskSetup
import com.abhinavxt.newsforge.core.desk.DeskPins
import com.abhinavxt.newsforge.core.desk.DeskSuggester
import com.abhinavxt.newsforge.data.DeskPreferences
import com.abhinavxt.newsforge.data.DeskRepository
import com.abhinavxt.newsforge.data.DeskShortcuts
import com.abhinavxt.newsforge.data.FakeDao
import com.abhinavxt.newsforge.data.FakePreferences
import com.abhinavxt.newsforge.data.desk.DeskTerminal
import com.abhinavxt.newsforge.work.DeskScheduling
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Test

class DeskPinsViewModelTest {

    /** Only what [DeskPreferences] asks of a Context; made without its constructor, which the JVM has none of. */
    private class Phone : ContextWrapper(null) {
        lateinit var file: FakePreferences
        override fun getApplicationContext(): Context = this
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences = file
    }

    private val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
    private val phone = (unsafe.javaClass.getMethod("allocateInstance", Class::class.java).invoke(unsafe, Phone::class.java) as Phone)
        .apply { file = FakePreferences() }

    private var broken = false
    private val stored = FakePreferences()
    private val failing = object : SharedPreferences by stored {
        override fun edit(): SharedPreferences.Editor {
            val editor = stored.edit()
            return object : SharedPreferences.Editor by editor {
                override fun putString(key: String, value: String?): SharedPreferences.Editor = apply { editor.putString(key, value) }
                override fun commit() = !broken
            }
        }
    }

    /** What the scheduler was told, in order. */
    private val told = java.util.concurrent.LinkedBlockingQueue<String>()
    private fun next() = told.poll(5, java.util.concurrent.TimeUnit.SECONDS)

    private val repository = DeskRepository(FakeDao())
    private val preferences = DeskPreferences(phone).apply { recentCommands = listOf("help", "portfolio") }
    private val model = DeskViewModel(
        repository,
        DeskTerminal(repository, CoroutineScope(kotlin.coroutines.EmptyCoroutineContext), { emptyMap() }, warn = {}),
        preferences,
        flowOf(DeskSuggester()),
        { DeskShortcuts(failing) },
        DeskScheduling(set = { told.add("set ${it.line} ${it.minuteOfDay} ${it.on}") }, remove = { told.add("remove") }),
        flowOf(AskSetup.NO_KEY),
    )

    private fun await(met: (DeskUiState) -> Boolean): DeskUiState = runBlocking { withTimeout(5_000) { model.uiState.first(met) } }

    @Test fun `a pin leaves the recent ones, and unpinning brings it back`() {
        model.pin("portfolio")
        val pinned = await { it.pins == listOf("portfolio") }
        assertEquals(listOf("help"), DeskPins.unpinned(pinned.recentCommands, pinned.pins))
        model.unpin("portfolio")
        val bare = await { it.pins.isEmpty() }
        assertEquals(listOf("help", "portfolio"), DeskPins.unpinned(bare.recentCommands, bare.pins))
    }

    @Test fun `a save that fails is said, until the sheet is opened again`() {
        broken = true
        model.pin("news")
        assertEquals(emptyList<String>(), await { it.saveFailed }.pins)
        model.forgetSaveFailure()
        await { !it.saveFailed }
    }

    @Test fun `each add, change, switch and removal is told to the scheduler once saved`() {
        model.addSchedule("preopen", 550)
        assertEquals("set preopen 550 true", next())
        val id = await { it.schedules?.size == 1 }.schedules!!.single().id
        model.changeSchedule(id, "market", 600)
        assertEquals("set market 600 true", next())
        model.switchSchedule(id, false)
        assertEquals("set market 600 false", next())
        model.removeSchedule(id)
        assertEquals("remove", next())
    }

    @Test fun `a schedule that could not be saved is not scheduled`() {
        broken = true
        model.addSchedule("preopen", 550)
        await { it.saveFailed }
        broken = false
        model.addSchedule("market", 600)
        assertEquals("set market 600 true", next())
    }
}
