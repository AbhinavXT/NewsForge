package com.abhinavxt.newsforge.core.desk

import com.abhinavxt.newsforge.core.quote.PriceAlerts
import com.abhinavxt.newsforge.core.mute.MuteKind
import com.abhinavxt.newsforge.core.mute.MuteRule
import com.abhinavxt.newsforge.core.notify.WatchTier
import com.abhinavxt.newsforge.core.quote.PriceAlertKind
import com.abhinavxt.newsforge.core.quote.PriceAlertRule
import com.abhinavxt.newsforge.core.rank.MarketClock
import com.abhinavxt.newsforge.core.scan.Formula
import com.abhinavxt.newsforge.core.scan.IndicatorAlert
import com.abhinavxt.newsforge.core.scan.IndicatorAlerts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZonedDateTime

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
            "Set: BEL rises above ₹410 (now ₹405.00). Rings once. Remove with `unalert p12`.",
            ListAnswers.priceSet(rule, false, quote(405.0), 405.0, now, now),
        )
        val unchecked = ListAnswers.priceSet(rule, false, null, 405.0, now, now)
        assertTrue(unchecked, "(last ₹405.00 at " in unchecked && "could not be checked" in unchecked)
    }

    private fun ist(day: Int, hour: Int, minute: Int = 0) =
        ZonedDateTime.of(2027, 1, day, hour, minute, 0, 0, MarketClock.ZONE).toInstant().toEpochMilli()

    @Test
    fun `with the market shut a level is judged on the last session's price, a day's move is not`() {
        // Friday's close, read on Saturday.
        val close = ist(15, 15, 30)
        val saturday = ist(16, 11)
        val old = DeskPayload("BEL", DeskPayload.KIND_EXCHANGE, close, ltp = 412.4, previousClose = 390.0)
        fun step(kind: PriceAlertKind, at: Double, quote: DeskPayload? = old, seen: Long = close, now: Long = saturday) =
            ListAnswers.priceStep("BEL", kind, at, emptyList(), quote, now, 412.4, seen)

        val refused = step(PriceAlertKind.ABOVE, 410.0) as AlertStep.Refuse
        assertTrue(refused.text, refused.text.startsWith("BEL is already at ₹412.40 (last session, 15 Jan 15:30)"))
        assertTrue(step(PriceAlertKind.BELOW, 450.0, quote = null) is AlertStep.Refuse)
        assertEquals(AlertStep.Add, step(PriceAlertKind.ABOVE, 420.0))
        assertEquals(AlertStep.Add, step(PriceAlertKind.MOVE, 3.0))
        // A price from before the last session, or an old one in market hours, stays unjudged.
        assertEquals(AlertStep.Add, step(PriceAlertKind.ABOVE, 410.0, quote = null, seen = ist(14, 15, 30)))
        assertEquals(AlertStep.Add, step(PriceAlertKind.ABOVE, 410.0, now = ist(18, 11)))

        val set = ListAnswers.priceSet(PriceAlertRule(1, "BEL", PriceAlertKind.ABOVE, 420.0), false, old, 412.4, close, saturday)
        assertTrue(set, "(last ₹412.40 at 15 Jan 15:30)" in set && "could not be checked" !in set)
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
        assertTrue("It is true now" in ListAnswers.indicatorSet(indicator, indicator.id, "RSI", false, true))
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

        val byHand = ListAnswers.unfollow("BEL", tier, false, false, 2)
        assertTrue(byHand.flip && "(it was set to Leveraged)" in byHand.text && "Its 2 alerts still stand." in byHand.text)
        assertTrue("stays watched" in ListAnswers.unfollow("BEL", tier, true, false, 0).text)
        val heldOnly = ListAnswers.unfollow("BEL", null, true, false, 0)
        assertFalse(heldOnly.flip)
        assertTrue("because you hold it" in heldOnly.text)
        assertEquals("You do not follow BEL. Nothing was changed.", ListAnswers.unfollow("BEL", null, false, false, 0).text)
    }

    @Test
    fun `the watchlist gives the time of an old price`() {
        val text = ListAnswers.watchlist(
            mapOf("BEL" to WatchTier.WATCHING, "TCS" to WatchTier.WATCHING),
            setOf("INFY"),
            mapOf("BEL" to quote(405.0, age = 86_400_000)),
            now,
        ).text
        assertTrue(text, "BEL ₹405.00 (" in text && "TCS no price on hand" in text && "Also held, not followed: INFY" in text)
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

    @Test
    fun `no command takes words it does not read`() {
        assertEquals(null, ListAnswers.unalertAsk(listOf("BEL", ">", "410")))
        assertEquals(null, ListAnswers.unalertAsk(listOf("BEL", "yes")))
        assertEquals(null, ListAnswers.unalertAsk(listOf("all", "yes", "please")))
        assertEquals(null, ListAnswers.unalertAsk(listOf("all", "now")))
        assertEquals(null, ListAnswers.unalertAsk(emptyList()))
        assertEquals(UnalertAsk("BEL", false), ListAnswers.unalertAsk(listOf("BEL")))
        assertEquals(UnalertAsk("all", true), ListAnswers.unalertAsk(listOf("all", "yes")))
        assertEquals(null, ListAnswers.tooMany(listOf("BEL"), 1, "unfollow SYM"))
        assertTrue("Nothing was changed" in ListAnswers.tooMany(listOf("BEL", "TCS"), 1, "unfollow SYM")!!)
        assertTrue(ListAnswers.muteAsk("unmute", "BEL TCS") is MuteAsk.Bad)
    }

    /** The line, read the way the terminal reads it. */
    private fun reread(line: String): AlertAsk {
        val words = line.split(" ")
        assertEquals(listOf("alert", "BEL"), words.take(2))
        return AlertLine.parse(words.drop(2))
    }

    @Test
    fun `a removed price alert can be typed again exactly`() {
        for (kind in PriceAlertKind.entries) {
            val at = if (kind.needsThreshold) 3500.55 else 0.0
            val listed = ListAnswers.listedPrice(PriceAlertRule(1, "BEL", kind, at), true)
            val expected = if (kind.needsThreshold) AlertAsk.Price(kind, at) else AlertAsk.Vwap(kind == PriceAlertKind.ABOVE_VWAP)
            assertEquals(expected, reread(listed.retype!!))
        }
        val above = ListAnswers.listedPrice(PriceAlertRule(1, "BEL", PriceAlertKind.ABOVE, 3500.5), true)
        assertEquals("rises above ₹3500.5", above.text)
        assertEquals("Removed: BEL rises above ₹3500.5. To set it again:\nalert BEL > 3500.5", ListAnswers.removed(listOf(above), false).text)
        // A level of nothing cannot be typed.
        val zero = ListAnswers.listedPrice(PriceAlertRule(1, "BEL", PriceAlertKind.MOVE, 0.0), true)
        assertTrue("cannot be typed" in ListAnswers.removed(listOf(zero), false).text)
    }

    @Test
    fun `a removed indicator alert can be typed again with its frame and repeat`() {
        for ((label, formula) in IndicatorAlerts.PRESETS) {
            for (frame in IndicatorAlerts.FRAMES) {
                for (repeat in listOf(true, false)) {
                    val canonical = Formula.format((Formula.parse(formula) as Formula.Parsed.Ok).query)
                    val alert = IndicatorAlert("ind-1", "BEL", label, canonical, repeat = repeat, frame = frame)
                    val line = ListAnswers.listedIndicator(alert).retype!!
                    val ask = reread(line) as AlertAsk.Indicator
                    assertEquals(line, Triple(canonical, frame, repeat), Triple(ask.formula, ask.frame, ask.repeat))
                }
            }
        }
        assertTrue(ListAnswers.listedIndicator(indicator.copy(label = "My own")).named)
        assertFalse(ListAnswers.listedIndicator(indicator.copy(label = "price < 699", formula = "close < 699")).named)
    }

    @Test
    fun `too few bars is said`() {
        val fresh = indicator.copy(lastHeld = false)
        assertTrue("may ring as soon as they arrive" in ListAnswers.indicatorSet(fresh, fresh.id, "RSI", false, false))
        val unknown = indicator.copy(lastHeld = null)
        assertTrue("starts watching when they arrive" in ListAnswers.indicatorSet(unknown, unknown.id, "RSI", false, false))
    }

    @Test
    fun `unfollowing a typed holding says what stops`() {
        val text = ListAnswers.unfollow("BEL", WatchTier.LEVERAGED, false, true, 0).text
        assertTrue(text, "no longer alerted" in text && "stays watched" !in text && "as Watching" in text)
        assertEquals("You hold BEL but do not follow it. Nothing was changed.", ListAnswers.unfollow("BEL", null, false, true, 0).text)
    }

    @Test
    fun aPausedAlertIsListedAsPausedAndNotAsRung() {
        val paused = ListAnswers.listedPrice(PriceAlertRule(1, "TMPV", PriceAlertKind.BELOW, 800.0), false, paused = true)
        val text = ListAnswers.alerts(listOf(paused), null).text
        assertTrue(text, text.startsWith("0 armed, 1 paused\n"))
        assertTrue(text, text.endsWith(PriceAlerts.PAUSED))
    }
}
