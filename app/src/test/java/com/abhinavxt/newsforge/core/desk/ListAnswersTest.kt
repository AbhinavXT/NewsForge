package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.mute.MuteKind
import com.abhinavxt.newsforge.core.mute.MuteRule
import com.abhinavxt.newsforge.core.notify.WatchTier
import com.abhinavxt.newsforge.core.quote.PriceAlertKind
import com.abhinavxt.newsforge.core.quote.PriceAlertRule
import com.abhinavxt.newsforge.core.scan.IndicatorAlert
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ListAnswersTest {

    private val now = 1_800_000_000_000L
    private fun quote(ltp: Double, age: Long = 0) = DeskPayload("BEL", DeskPayload.KIND_QUOTE, now - age, ltp = ltp)
    private fun held(id: Long, at: Double, armed: Boolean) =
        HeldPriceAlert(PriceAlertRule(id, "BEL", PriceAlertKind.ABOVE, at), armed)

    private fun step(at: Double, held: List<HeldPriceAlert> = emptyList(), quote: DeskPayload? = quote(405.0)) =
        ListAnswers.priceStep("BEL", PriceAlertKind.ABOVE, at, held, quote, now)

    @Test
    fun `a new price alert is added, a duplicate refused and a rung one re-armed`() {
        assertEquals(AlertStep.Add, step(410.0))
        assertEquals(AlertStep.Refuse("Already set (p12). Nothing was changed."), step(410.0, listOf(held(12, 410.0, true))))
        assertEquals(AlertStep.Rearm("12"), step(410.0, listOf(held(12, 410.0, false))))
    }

    @Test
    fun `a level already true is not set, unless the price is old`() {
        val refused = step(400.0) as AlertStep.Refuse
        assertTrue(refused.text, refused.text.startsWith("BEL is already at ₹405.00"))
        assertTrue(refused.text.endsWith("Nothing was set."))
        assertEquals(AlertStep.Add, step(400.0, quote = quote(405.0, age = 3_600_000)))
        assertEquals(AlertStep.Add, step(400.0, quote = null))
    }

    @Test
    fun `the wording says when the price could not be checked`() {
        val rule = PriceAlertRule(12, "BEL", PriceAlertKind.ABOVE, 410.0)
        assertEquals(
            "Set: BEL rises above ₹410.00 (now ₹405.00). Rings once. Remove with `unalert p12`.",
            ListAnswers.priceSet(rule, false, quote(405.0), 405.0, now, now),
        )
        val unchecked = ListAnswers.priceSet(rule, false, null, 405.0, now, now)
        assertTrue(unchecked, "(last ₹405.00 at " in unchecked && "could not be checked" in unchecked)
    }

    private val indicator = IndicatorAlert("ind-1700000048213", "BEL", "RSI", "rsi(14) > 70", lastHeld = true)

    @Test
    fun `an indicator alert is matched on formula and frame`() {
        assertEquals(AlertStep.Add, ListAnswers.indicatorStep(indicator, emptyList()))
        assertEquals(
            AlertStep.Refuse("Already set (i48213). Nothing was changed."),
            ListAnswers.indicatorStep(indicator, listOf(indicator)),
        )
        assertEquals(AlertStep.Rearm(indicator.id), ListAnswers.indicatorStep(indicator, listOf(indicator.copy(armed = false))))
        assertTrue("It is true now" in ListAnswers.indicatorSet(indicator, indicator.id, "RSI", false))
    }

    private fun alert(id: String, symbol: String, armed: Boolean = true) =
        ListedAlert(id, id, id.startsWith("p"), symbol, "rises above ₹410", armed)

    @Test
    fun `all needs yes`() {
        val all = listOf(alert("p1", "BEL"), alert("i2", "TCS"))
        val asked = ListAnswers.unalert("all", false, all) as UnalertPick.Refuse
        assertEquals("This removes 2 alerts. Send `unalert all yes`. Nothing was changed.", asked.text)
        assertEquals(UnalertPick.Remove(all), ListAnswers.unalert("all", true, all))
    }

    @Test
    fun `removing by id, by symbol, and a shared id`() {
        val all = listOf(alert("i48213", "BEL"), alert("i48213", "TCS"), alert("p1", "BEL"))
        assertEquals(UnalertPick.Remove(listOf(all[2])), ListAnswers.unalert("P1", false, all))
        assertEquals(UnalertPick.Remove(listOf(all[0], all[2])), ListAnswers.unalert("bel", false, all))
        val clash = ListAnswers.unalert("i48213", false, all) as UnalertPick.Refuse
        assertTrue("BEL" in clash.text && "TCS" in clash.text && "Nothing was changed." in clash.text)
        val missing = ListAnswers.unalert("p9", false, all) as UnalertPick.Refuse
        assertEquals("No alert p9. `alerts` lists them. Nothing was changed.", missing.text)
    }

    @Test
    fun `armed alerts are listed first and Zerodha is mentioned only when it has some`() {
        val all = listOf(alert("p1", "BEL", armed = false), alert("p2", "TCS"))
        assertEquals("1 armed, 1 rung\np2 TCS rises above ₹410\np1 BEL rises above ₹410, rung", ListAnswers.alerts(all, null).text)
        assertEquals("No alerts set.", ListAnswers.alerts(emptyList(), null).text)
        assertFalse("Zerodha" in ListAnswers.removed(all, false).text)
        assertTrue("Alerts kept at Zerodha are separate" in ListAnswers.removed(all, true).text)
    }

    @Test
    fun `follow and unfollow for by hand, held, both and neither`() {
        val tier = WatchTier.LEVERAGED
        assertFalse(ListAnswers.follow("BEL", tier, false).flip)
        assertFalse("holdings" in ListAnswers.follow("BEL", null, false).text)
        assertTrue("holdings" in ListAnswers.follow("BEL", null, true).text)
        assertTrue(ListAnswers.follow("BEL", null, true).flip)

        val byHand = ListAnswers.unfollow("BEL", tier, false, 2)
        assertTrue(byHand.flip && "(it was set to Leveraged)" in byHand.text && "Its 2 alerts still stand." in byHand.text)
        assertTrue("stays watched" in ListAnswers.unfollow("BEL", tier, true, 0).text)
        val heldOnly = ListAnswers.unfollow("BEL", null, true, 0)
        assertFalse(heldOnly.flip)
        assertTrue("because you hold it" in heldOnly.text)
        assertEquals("You do not follow BEL. Nothing was changed.", ListAnswers.unfollow("BEL", null, false, 0).text)
    }

    @Test
    fun `the watchlist gives the time of an old price`() {
        val text = ListAnswers.watchlist(
            mapOf("BEL" to WatchTier.WATCHING, "TCS" to WatchTier.WATCHING),
            setOf("INFY"),
            mapOf("BEL" to quote(405.0, age = 86_400_000)),
            now,
        ).text
        assertTrue(text, "BEL ₹405.00 (" in text && "TCS no price on hand" in text && "you hold them: INFY" in text)
        assertEquals("You follow no stocks. `follow BEL` adds one.", ListAnswers.watchlist(emptyMap(), emptySet(), emptyMap(), now).text)
    }

    @Test
    fun `mute forms`() {
        fun rule(rest: String) = (ListAnswers.muteAsk("mute", rest) as MuteAsk.Rule).rule
        assertEquals(MuteRule(MuteKind.SYMBOL, "BEL"), rule("bel"))
        assertEquals(MuteRule(MuteKind.SOURCE, "Business Line"), rule("source Business Line"))
        assertEquals(MuteRule(MuteKind.KEYWORD, "Tarot card"), rule("word Tarot card"))
        assertTrue(ListAnswers.muteAsk("mute", "") is MuteAsk.Bad)
        assertTrue(ListAnswers.muteAsk("mute", "word") is MuteAsk.Bad)
        assertTrue(ListAnswers.muteAsk("mute", "tarot card") is MuteAsk.Bad)
    }

    @Test
    fun `mute answers count and list`() {
        val bel = MuteRule(MuteKind.SYMBOL, "BEL")
        val text = ListAnswers.muted(bel, 14, followed = true, held = true).text
        assertTrue(text, "14 stories are hidden" in text && "`unmute BEL`" in text && "You hold BEL" in text)
        assertEquals("Nothing is muted.", ListAnswers.mutes(emptyList()).text)
        val many = (1..15).map { MuteRule(MuteKind.KEYWORD, "word$it") } + bel
        val listed = ListAnswers.mutes(many).text.lines()
        assertEquals("BEL", listed[1])
        assertEquals("and 4 more", listed.last())
        assertEquals("Mint", ListAnswers.nearestOutlets("mnt", listOf("Reuters", "Mint", "Moneycontrol", "Hindu")).first())
    }
}
