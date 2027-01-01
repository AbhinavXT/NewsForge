package com.abhinavxt.newsforge.ui.home

import com.abhinavxt.newsforge.core.home.HomePin
import com.abhinavxt.newsforge.core.home.LauncherShortcuts
import com.abhinavxt.newsforge.ui.nav.Detail
import org.junit.Assert.assertEquals
import org.junit.Test

class LauncherShortcutTargetTest {
    @Test
    fun theOfferedScreensOpen() {
        assertEquals(
            listOf(Detail.Scans(), Detail.Ipos, Detail.Ask(), Detail.Paper()).map { PinTarget.Open(it) },
            LauncherShortcuts.SCREENS.map { HomePin.Screen(it).target() },
        )
    }
}
