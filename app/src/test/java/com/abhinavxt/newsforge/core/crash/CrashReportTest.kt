package com.abhinavxt.newsforge.core.crash

import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashReportTest {
    private val ist = ZoneId.of("Asia/Kolkata")

    @Test fun `nothing to report is no report`() = assertNull(CrashReport.text("a", "p", emptyList(), ist))

    @Test fun `the newest crash comes first and only a few are kept`() {
        val text = CrashReport.text("NewsForge 1", "Phone", (1..9L).map { CrashNote(it * 60_000, "kind$it") }, ist)!!
        assertTrue(text.startsWith("NewsForge 1\nPhone\n\n1 Jan 1970, 05:39:00 · kind9"))
        assertFalse("kind5" in text)
        assertTrue("kind6" in text)
    }

    @Test fun `an exception joins the system's record of the same end`() {
        val system = listOf(CrashNote(100_000, "Error", "crash"), CrashNote(900_000, "Freeze"))
        val wrote = listOf(CrashNote(99_000, "Error", trace = "boom"), CrashNote(500_000, "Error", trace = "alone"))
        val joined = CrashReport.joined(system, wrote)
        assertEquals(listOf("boom", null, "alone"), joined.map { it.trace })
        assertEquals("crash", joined[0].description)
    }

    @Test fun `long traces keep the top of every cause`() {
        val frames = (1..100).joinToString("\n") { "\tat a.b.c$it(SourceFile:$it)" }
        val short = CrashReport.shorten("java.lang.A: x\n$frames\nCaused by: java.lang.B: y\n$frames")
        assertTrue("Caused by: java.lang.B: y\n\tat a.b.c1(" in short)
        assertFalse("c41(" in short)
    }

    @Test fun `links lose their query and keys are left out`() {
        val said = CrashReport.clean(
            "Failed https://api.kite.trade/x?api_key=abc123&access_token=zzz999 for token abcd1234:QwErTy0987654321zxcv and Authorization: Bearer9x8y7z",
        )
        for (secret in listOf("abc123", "zzz999", "abcd1234", "QwErTy", "9x8y7z")) assertFalse(secret, secret in said)
        assertTrue("https://api.kite.trade/x?…" in said)
    }

    @Test fun `what names the fault is kept`() {
        val line = "java.lang.IllegalArgumentException: Key \"wm-title\" was already used. If you are using LazyColumn/Row"
        assertEquals(line, CrashReport.clean(line))
        val frame = "\tat androidx.compose.ui.node.LayoutNodeSubcompositionsState2.a(r8-map-id-0123456789abcdef0123456789abcdef:12)"
        assertEquals(frame, CrashReport.clean(frame))
        val native = "libandroid_runtime_12_long_name.so\n_ZN7android10uirenderE12prepareTreeERNS0_8TreeInfoE"
        assertEquals(native, CrashReport.clean(native))
    }

    @Test fun `only code names are read from a native record`() {
        val record = "\u0001secretnote access9999\u0000SIGSEGV\u0002/system/lib64/libhwui.so\u0000_ZN7android10uirenderE\u0003".toByteArray(Charsets.ISO_8859_1)
        assertEquals("SIGSEGV\nlibhwui.so\n_ZN7android10uirenderE", CrashReport.nativeNames(record))
    }

    @Test fun `a freeze keeps the main thread alone`() {
        assertEquals("\"main\" prio=5\n  at a.b", CrashReport.mainThread("head\n\n\"main\" prio=5\n  at a.b\n\n\"other\" prio=5\n  at c"))
        assertEquals("", CrashReport.mainThread("nothing"))
    }
}
