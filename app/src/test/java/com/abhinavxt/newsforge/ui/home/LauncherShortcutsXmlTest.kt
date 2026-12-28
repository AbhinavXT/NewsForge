package com.abhinavxt.newsforge.ui.home

import com.abhinavxt.newsforge.MainActivity
import com.abhinavxt.newsforge.core.home.HomePin
import com.abhinavxt.newsforge.core.home.LauncherShortcuts
import com.abhinavxt.newsforge.ui.nav.Detail
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

class LauncherShortcutsXmlTest {
    @Test
    fun theDeclaredShortcutsOpenTheirScreens() {
        val xml = File("src/main/res/xml/shortcuts.xml").readText()
        val names = Regex("""android:name="([^"]+)"\s+android:value="([^"]+)"""").findAll(xml).map { it.destructured }.toList()
        assertEquals(List(names.size) { MainActivity.EXTRA_OPEN_SCREEN }, names.map { (name, _) -> name })
        val screens = names.map { (_, value) -> LauncherShortcuts.screen(value) }
        assertEquals(LauncherShortcuts.SCREENS, screens)
        assertEquals(
            listOf(Detail.Scans(), Detail.Ipos, Detail.Ask, Detail.Paper()).map { PinTarget.Open(it) },
            screens.map { HomePin.Screen(it!!).target() },
        )
    }
}
