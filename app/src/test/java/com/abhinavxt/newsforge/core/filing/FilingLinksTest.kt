package com.abhinavxt.newsforge.core.filing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FilingLinksTest {

    @Test
    fun webPdfsAreShownInTheApp() {
        listOf(
            "https://nsearchives.nseindia.com/corporate/INFY_14102026_Outcome.pdf",
            "HTTPS://example.com/a/b.PDF",
            "https://example.com/r.pdf?token=a|b:c#page=2",
        ).forEach { assertEquals(it, LinkKind.PDF, FilingLinks.kind(it)) }
    }

    @Test
    fun otherFilesGoToTheBrowserAndPagesStayPages() {
        listOf("https://x.com/a.zip", "https://x.com/a.xml", "content://x/a.pdf", "https://x.com/deck.pptx?v=1")
            .forEach { assertEquals(it, LinkKind.FILE, FilingLinks.kind(it)) }
        listOf("https://x.com/story", "https://example.pdf", "https://x.com/view?file=a.pdf", "https://x.com/AnnPdfOpen.aspx?Pname=a.pdf", "")
            .forEach { assertEquals(it, LinkKind.PAGE, FilingLinks.kind(it)) }
    }

    @Test
    fun aPdfWithoutTlsGoesToTheBrowser() {
        assertEquals(LinkKind.FILE, FilingLinks.kind("http://example.com/a/b.PDF"))
        assertEquals(LinkKind.PAGE, FilingLinks.kind("http://example.com/story"))
    }

    @Test
    fun bseIsKnownByItsHost() {
        assertTrue(FilingLinks.isBse("https://www.bseindia.com/a.pdf"))
        assertFalse(FilingLinks.isBse("https://bseindia.com.evil.test/a.pdf"))
    }

    @Test
    fun onlyTheExchangesOwnHostsAreTheExchanges() {
        assertTrue(FilingLinks.isNse("https://nsearchives.nseindia.com/a.pdf"))
        assertTrue(FilingLinks.isNse("https://nsearchives.nseindia.in/a.pdf"))
        assertTrue(FilingLinks.isNse("https://WWW.NSEINDIA.COM/a.pdf"))
        assertFalse(FilingLinks.isNse("https://nseindia.com.evil.test/a.pdf"))
        assertFalse(FilingLinks.isNse("https://nseindia.com@evil.test/a.pdf"))
        assertFalse(FilingLinks.isNse("https://www.bseindia.com/a.pdf"))
    }
}
