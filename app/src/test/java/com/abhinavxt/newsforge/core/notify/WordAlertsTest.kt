package com.abhinavxt.newsforge.core.notify

import com.abhinavxt.newsforge.core.feed.FeedKind
import com.abhinavxt.newsforge.core.rank.MarketClock
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WordAlertsTest {

    private fun filing(text: String, subject: String = "General Updates", symbol: String = "TCS", filedAt: Long? = 2_000) =
        Filing("id-$symbol-${text.hashCode()}", symbol, subject, text, filedAt, "https://example.invalid/a.pdf")

    private fun match(word: WordAlert, filing: Filing, mine: Set<String> = setOf("TCS")) =
        WordAlerts.match(FeedKind.NSE_ANNOUNCEMENT, filing, listOf(word), mine, 5_000)

    private fun word(phrase: String, everyStock: Boolean = false, madeAt: Long = 1_000) = WordAlert(phrase, everyStock, madeAt)

    @Test fun `whole words ignoring case`() {
        assertNotNull(WordAlerts.find("order", "Receipt of ORDER worth"))
        assertNull(WordAlerts.find("order", "A disorder in the reordering"))
        assertNull(WordAlerts.find("order", "Orders received"))
    }

    @Test fun `a phrase is its words in order, one after another`() {
        assertNotNull(WordAlerts.find("Order Win", "a large order-win today"))
        assertNull(WordAlerts.find("order win", "win of an order"))
        assertNull(WordAlerts.find("order win", "order to win"))
    }

    @Test fun `under three letters is refused`() {
        assertNull(WordAlerts.clean("ai"))
        assertNull(WordAlerts.clean("12345"))
        assertEquals("order win", WordAlerts.clean("  order   win "))
    }

    @Test fun `the sentence holding the word, abbreviations kept whole`() {
        val text = "The Board met today. Order worth Rs. 500 crore from M/s. Acme Ltd. Pune was won. Regards."
        assertEquals(
            "Order worth Rs. 500 crore from M/s. Acme Ltd. Pune was won.",
            match(word("acme"), filing(text))?.sentence,
        )
    }

    @Test fun `a long text is cut around the word`() {
        val text = "word ".repeat(200) + "buyback " + "word ".repeat(200)
        val sentence = match(word("buyback"), filing(text))!!.sentence
        assertTrue("buyback" in sentence)
        assertTrue(sentence.length <= 302)
    }

    @Test fun `followed and held only, unless asked for every stock`() {
        val other = filing("A buyback", symbol = "ITC")
        assertNull(match(word("buyback"), other))
        assertNotNull(match(word("buyback", everyStock = true), other))
    }

    @Test fun `a filing from before the word does not ring`() {
        assertEquals(false, match(word("buyback", madeAt = 3_000), filing("A buyback"))?.ring)
        assertEquals(true, match(word("buyback", madeAt = 2_000), filing("A buyback"))?.ring)
    }

    @Test fun `with no filing time the first reading of a list is silent`() {
        val timeless = filing("A buyback", filedAt = null)
        assertEquals(false, match(word("buyback"), timeless)?.ring)
        val read = word("buyback").copy(read = setOf(FeedKind.NSE_ANNOUNCEMENT))
        assertEquals(false, match(read, timeless)?.ring)
        assertEquals(true, WordAlerts.match(FeedKind.NSE_ANNOUNCEMENT, timeless, listOf(read), setOf("TCS"), 5_000, fresh = true)?.ring)
    }

    @Test fun `a row with no filing time is new only inside what was listed`() {
        fun day(date: String) = LocalDate.parse(date).atStartOfDay(MarketClock.ZONE).toInstant().toEpochMilli()
        val now = day("2026-12-28") + 3_600_000
        val before = Listed(setOf("id-old"), day("2027-01-10"))
        fun row(date: String?, id: String = "id-new") =
            Filing(id, "TCS", "Dividend", "", null, "", date?.let(::day))
        assertTrue(WordAlerts.isNew(row("2027-01-05"), before, now))
        assertTrue(WordAlerts.isNew(row("2026-12-28"), before, now))
        assertFalse(WordAlerts.isNew(row("2027-01-05", "id-old"), before, now))
        assertFalse(WordAlerts.isNew(row("2027-01-11"), before, now))
        assertFalse(WordAlerts.isNew(row("2026-12-27"), before, now))
        assertFalse(WordAlerts.isNew(row(null), before, now))
        assertFalse(WordAlerts.isNew(row("2027-01-05"), null, now))
        assertFalse(WordAlerts.isNew(row("2027-01-05"), Listed(emptySet(), null), now))
    }

    @Test fun `a word only in the subject shows the subject`() {
        val found = match(word("buyback"), filing("The Board met today.", subject = "Buyback of shares"))!!
        assertEquals("Buyback of shares", found.sentence)
    }

    @Test fun `words in Devanagari are whole words with their vowel signs`() {
        assertNotNull(WordAlerts.find("लाभांश घोषित", "कंपनी ने लाभांश घोषित किया।"))
        assertNull(WordAlerts.find("लाभ", "लाभांश घोषित"))
        assertEquals("लाभांश", WordAlerts.clean(" लाभांश "))
    }

    @Test fun `an ex-date is not taken for the time of filing`() {
        val row = mapOf("symbol" to "itc", "subject" to "Dividend", "exDate" to "05-Jan-2027")
        assertNull(WordAlerts.filing(FeedKind.NSE_CORP_ACTION, row)?.filedAt)
    }

    @Test fun `the notice names three and counts the rest`() {
        val one = match(word("buyback"), filing("A buyback"))!!
        val (title, lines) = WordAlerts.notice(List(5) { one.copy(id = "$it") })
        assertEquals("5 filings have your words", title)
        assertEquals(4, lines.size)
        assertEquals("and 2 more", lines.last())
    }
}
