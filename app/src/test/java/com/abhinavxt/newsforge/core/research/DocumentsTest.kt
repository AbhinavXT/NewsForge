package com.abhinavxt.newsforge.core.research

import com.abhinavxt.newsforge.core.links.Filing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class DocumentsTest {

    private val readOn = LocalDate.of(2026, 12, 28)

    private fun fixture(name: String): PageDocuments =
        Documents.parse(javaClass.getResource("/research/screener-$name.html")!!.readText(), readOn)!!

    private fun page(section: String): PageDocuments =
        Documents.parse("<ul id=top-ratios><li>x</li></ul><section id=documents>$section</section>", readOn)!!

    private val bse = "https://www.bseindia.com/xml-data/corpfiling/AttachHis"
    private val pdf = "https://www.bseindia.com/stockinfo/AnnPdfOpen.aspx?Pname="

    @Test
    fun tcs() {
        val d = fixture("tcs")
        assertEquals(15, d.annualReports!!.size)
        assertEquals(
            Document(DocumentKind.ANNUAL_REPORT, "Annual Report 2026", null, "BSE", "$bse/ad42e748-d73c-4c79-8c52-bcf1b1399bc1.pdf"),
            d.annualReports.first(),
        )
        assertEquals(6, d.ratings!!.size)
        assertEquals(
            Document(DocumentKind.RATING, "Rating update", "20 Aug 2026", "ICRA", "https://www.icra.in/Rationale/ShowRationaleReport/?Id=145048"),
            d.ratings.first(),
        )
        assertEquals("25 Aug 2025", d.ratings[1].date)
        // 45 calls on the page; the chips without a link are not documents.
        assertEquals(TCS_SLIDES, d.slides!!.size)
        assertEquals(
            Document(DocumentKind.SLIDES, "Investor slides", "Dec 2026", null, "${pdf}db933338-2d0d-4686-9de3-8933d5a65070.pdf"),
            d.slides.first(),
        )
        assertEquals(TCS_CALLS, d.calls!!.size)
        assertEquals(
            Document(DocumentKind.CALL, "Transcript", "Oct 2026", null, "${pdf}7dc14216-f892-46f1-bf82-5c7b387a83b9.pdf"),
            d.calls.first(),
        )
        // The recording beside it is on the company's own site, which is named.
        assertEquals("Recording", d.calls[1].title)
        assertEquals("tcs.com", d.calls[1].host)
    }

    @Test
    fun sbin() {
        val d = fixture("sbin")
        assertEquals(15, d.annualReports!!.size)
        assertEquals("Annual Report 2026", d.annualReports.first().title)
        assertEquals("$bse/faa17496-838f-432d-a39f-32d82156799c.pdf", d.annualReports.first().url)
        assertEquals(6, d.ratings!!.size)
        assertEquals(
            Document(
                DocumentKind.RATING, "Rating update", "18 Dec 2026", "CARE",
                "https://www.careratings.com/uploads/CompanyFiles/PR/202612195749_State%20Bank%20of%20India.pdf",
            ),
            d.ratings.first(),
        )
        assertEquals(SBIN_SLIDES, d.slides!!.size)
        assertEquals("Nov 2026", d.slides.first().date)
        assertEquals("${pdf}211c37d3-4d09-4ba6-a104-b5715dc05ff7.pdf", d.slides.first().url)
        assertEquals(SBIN_CALLS, d.calls!!.size)
        assertEquals("${pdf}91e92b69-f201-4d3b-9060-9f75feee9a58.pdf", d.calls.first().url)
        assertEquals("sbi.bank.in", d.calls[1].host)
        val every = d.annualReports + d.slides + d.calls + d.ratings
        assertTrue(every.none { "Summary" in it.title || it.url!!.contains("summary") })
    }

    @Test
    fun emptyChipsAreNotDocuments() {
        val d = page(
            """<div class="documents concalls"><h3>Concalls</h3><ul class="list-links"><li><div class="nowrap">Dec 2026</div>
            <div class="button-chip">Transcript</div><button class="button-chip">AI Summary</button>
            <div class="button-chip">PPT</div><a href="http://example.com/a.mp3">REC</a></li></ul></div>""",
        )
        assertEquals(emptyList<Document>(), d.calls)
        assertEquals(emptyList<Document>(), d.slides)
    }

    @Test
    fun aMissingSectionIsNotAnEmptyOne() {
        val d = page("""<div class="documents"><h3>Credit ratings</h3><ul class="list-links"></ul></div>""")
        assertEquals(emptyList<Document>(), d.ratings)
        assertNull(d.annualReports)
        assertNull(d.slides)
        assertNull(d.calls)
        assertNull(Documents.parse("<h1>Login</h1>", readOn))
    }

    @Test
    fun aDateWithoutAYearOverNewYear() {
        val january = LocalDate.of(2027, 1, 3)
        assertEquals(LocalDate.of(2026, 12, 28), Documents.ratingDate("28 Dec", january))
        assertEquals(LocalDate.of(2027, 1, 3), Documents.ratingDate("3 Jan", january))
        assertEquals(LocalDate.of(2026, 1, 4), Documents.ratingDate("4 Jan", january))
        assertEquals(LocalDate.of(2024, 2, 29), Documents.ratingDate("29 Feb", january))
        assertEquals(LocalDate.of(2025, 8, 25), Documents.ratingDate("25 Aug 2025", january))
        assertNull(Documents.ratingDate("yesterday", january))
    }

    @Test
    fun onlyExchangesAndAgenciesGoUnnamed() {
        assertNull(Documents.otherHost("https://www.bseindia.com/a.pdf"))
        assertNull(Documents.otherHost("https://archives.nseindia.com/a.zip"))
        // NSE's announcement attachments are served from nseindia.in.
        assertNull(Documents.otherHost("https://nsearchives.nseindia.in/corporate/a.pdf"))
        assertNull(Documents.otherHost("https://crisil.com/a.html"))
        assertEquals("notbseindia.com", Documents.otherHost("https://notbseindia.com/a"))
        assertEquals("bseindia.com.evil.in", Documents.otherHost("https://bseindia.com.evil.in/a"))
        assertEquals("evil.in", Documents.otherHost("https://www.bseindia.com@evil.in/a"))
        assertEquals("evil.in", Documents.otherHost("https://evil.in\\@bseindia.com/a"))
        assertEquals("youtu.be", Documents.otherHost("https://youtu.be/x"))
    }

    @Test
    fun announcementsAndSearch() {
        val list = Documents.announcements(
            listOf(
                Filing(1_700_000_000_000L, "Credit Rating", "ICRA has reaffirmed", "http://nsearchives.nseindia.com/a.pdf"),
                Filing(1_790_000_000_000L, "Press Release", "A deal with a bank", "https://nsearchives.nseindia.com/b.pdf"),
            ),
        )
        assertEquals("Press Release", list.first().title)
        // Not https, so listed without a link.
        assertNull(list[1].url)
        assertEquals(1, Documents.search(list, "  RATING  reaffirmed ").size)
        assertEquals(0, Documents.search(list, "rating bank").size)
        assertEquals(1, Documents.search(list, "release deal").size)
        assertEquals(2, Documents.search(list, "").size)
    }

    private companion object {
        const val TCS_SLIDES = 17
        const val TCS_CALLS = 53
        const val SBIN_SLIDES = 41
        const val SBIN_CALLS = 27
    }
}
