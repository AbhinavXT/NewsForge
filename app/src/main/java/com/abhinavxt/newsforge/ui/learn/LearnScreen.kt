package com.abhinavxt.newsforge.ui.learn

import com.abhinavxt.newsforge.core.notify.AlertType
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.Eyebrow
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SegmentedControl
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.theme.NumStyle

/** One lesson: what the signal is, why it tends to work, and how the score reads it. */
data class Lesson(
    val title: String,
    val tag: String,
    val what: String,
    val points: List<String>,
    val inScore: String,
)

/**
 * What moves a stock, in the order a buyer should ask: is the market with me, who is
 * buying, where is the price, what is the news, how did it take its results, who owns
 * it, is the business good and fairly priced, and what could trap me.
 */
object Lessons {
    val ALL = listOf(
        Lesson(
            "What the buy-strength score is", "Start here",
            "One number from 0 to 100 for how much evidence lines up behind buying a stock now. 50 means no edge either way.",
            listOf(
                "Eleven pillars in two layers. The trade layer (alignment, flow, zone, news, trend) is what the tape says this week. The invest layer (owners, quality, value, growth, momentum, results) is what the business says over months.",
                "The horizon you pick sets the blend: intraday is 85% trade, swing 60%, long term 20%.",
                "Each rule gives −1 to +1 with a plain reason. Missing data counts as neutral, not against the stock, and the coverage figure says how much was there.",
                "Red flags multiply the score down (never below half) and some cap it: a stock under surveillance cannot score above 40, however good its chart.",
                "Bands: 70+ strong, 58–69 favourable, 43–57 neutral, 31–42 weak, 30 or less avoid.",
                "Each score is judged against the Nifty over five sessions, both counted from the moment it was given, or from that day's close where that is not known. The judged record can move the pillars' weights a little.",
                "It is a screen, not a forecast. Use Score check to see whether its bands have actually beaten the average on the stocks you look at.",
            ),
            "On a stock's report, tap any pillar to see its rules.",
        ),
        Lesson(
            "Alignment: stock, sector, market, VWAP", "Trade",
            "Most stocks move with their market and sector. A move carries best when all of them push the same way.",
            listOf(
                "Moving more than usual: today's move is at least half the stock's normal daily range (ATR). Ordinary noise says nothing.",
                "Sector the same way: a bank rising while banks fall is either special news or a trap; with its sector it has a tailwind.",
                "Market the same way: breadth (the median stock) or the Nifty going the same direction.",
                "Above VWAP: the volume-weighted average price is what the day's buyers paid on average. Above it they are in profit and tend to add; below it they are trapped and tend to sell rallies.",
                "This four-point rule is how order-block.com filters its top-20 lists: strength against the stock's own normal, sector and breadth agreeing, and the right side of VWAP.",
                "Relative strength also counts: a stock up 1% on a day the market is down 1% is two points stronger than the tape.",
            ),
            "Alignment pillar: the four checks, strength against market and sector, and VWAP.",
        ),
        Lesson(
            "Order blocks and liquidity", "Trade",
            "Big buyers leave footprints: a sharp move away from a price often starts from a zone where large orders sat, and price tends to react when it returns there.",
            listOf(
                "Displacement: a bar whose body is over 1.5 ATR and closes through the last swing high or low. Something big just happened.",
                "Order block: the last opposite-coloured bar before that displacement. A bullish block (demand) sits below price; a bearish block (supply) above.",
                "A block stays live until price trades back through it. Buying at a live demand zone gives a nearby, logical stop just below it.",
                "Liquidity: stop orders cluster at equal highs and lows and at the previous day's high and low. Price is drawn to them.",
                "A sweep or trap: price runs a level, triggers the stops, then closes back inside. A sweep of the lows at a demand zone is a classic turn.",
                "Room to resistance: buying just under a swing high leaves little upside before sellers return.",
            ),
            "Zone pillar: distance to the live block, recent sweeps and room to the next swing high.",
        ),
        Lesson(
            "Who is buying: open interest, delivery, volume", "Trade",
            "Price says what happened; positioning says who did it.",
            listOf(
                "Futures open interest is contracts still held open. Read with price: up and OI up is long build-up (fresh buying); up and OI down is short covering (shorts buying back, often short-lived); down and OI up is short build-up (fresh selling); down and OI down is long unwinding (buyers leaving).",
                "Delivery percentage is the share of traded shares actually taken home rather than flipped intraday. High delivery on a rising day is accumulation; high delivery on a falling day is holders getting out.",
                "Relative volume compares today with the stock's normal volume for the time of day. Moves on 1.5× volume or more are believed; moves on thin volume tend to fade.",
                "The resting order book (bids against offers) is a weak, easily spoofed signal, so it carries little weight.",
            ),
            "Flow pillar: OI build-up from yesterday's F&O file, delivery, relative volume and the book.",
        ),
        Lesson(
            "News: what moves a price and what does not", "Trade",
            "The headline matters less than how the price takes it.",
            listOf(
                "Stories that move stocks: order wins, mergers and stake deals, results, regulatory action, rating changes, bulk and block deals. Opinion pieces and roundups rarely do.",
                "A story picked up by several outlets matters more than one wire item.",
                "News fades fast. The score halves a story's pull every two days and ignores anything older than a week.",
                "Good news and the price agrees: confirmation. Good news sold: the market expected more, a warning. Bad news shrugged off: sellers are exhausted, often bullish.",
                "Tone here comes from a word list, not a model, so read the headline yourself before acting.",
            ),
            "News pillar: tone weighted by recency, weight and reach; whether the price agrees; the latest big story.",
        ),
        Lesson(
            "Results and the drift after them", "Invest",
            "Stocks that jump on results and hold the jump tend to keep drifting the same way for weeks. Academics call it post-earnings-announcement drift (Bernard and Thomas, 1989), and it has been found in many markets.",
            listOf(
                "Watch the first session's reaction, not the numbers alone: the market has already priced the estimate.",
                "A gap that holds a week later is a stronger sign than one given back.",
                "A stock that usually rises after results has buyers who trust its numbers.",
                "Holding across a results date is a coin toss on the gap, whatever the chart says, so a result due within two days is a red flag.",
            ),
            "Results pillar: the last result's day and week move, and how often it rose after results.",
        ),
        Lesson(
            "Materials, deals and partners", "Both",
            "A company's price is tied to what it buys, what it sells and who it deals with. Company web draws those links for any stock.",
            listOf(
                "A cost that jumps squeezes margins until the company can raise its own prices. The profit hit usually shows a quarter or two later, because old stock is used up first.",
                "The same material helps one stock and hurts another: crude up is good for a producer, bad for paint makers and airlines.",
                "Size an order against the company. ₹500 crore is a year's work for one firm and a rounding error for another. Lowest bidder (L1) is not yet an order.",
                "News about a customer can reach its supplier late. Cohen and Frazzini (2008) found buying suppliers after their customers' good news earned about 1.55% a month; a later working paper found the effect gone from large stocks and negative in 2005–2018. Treat it as a lead to check, not a system.",
                "Compare every reaction with the Nifty's move that day, and look at several deals before calling it a habit.",
            ),
            "Not in the score: Company web is for understanding a stock, not ranking it.",
        ),
        Lesson(
            "Trend and momentum", "Both",
            "Winners tend to keep winning for a while. Over 3 to 12 months this is one of the best-documented patterns in markets (Jegadeesh and Titman, 1993).",
            listOf(
                "Six- and twelve-month returns carry the effect. The most recent month tends to reverse, so the twelve-month rule leaves it out.",
                "Stocks near their 52-week high tend to do better than those far below it (George and Hwang, 2004): buyers anchored to the old high hold back, then chase.",
                "Price above its 200-day average marks a long uptrend; above a rising 20-day, itself above the 50, a short one.",
                "RSI between 55 and 78 means buyers in charge; above 78 the move is stretched and late to chase; below 45 sellers lead.",
                "Momentum crashes happen when markets turn sharply, which is why red flags and alignment sit beside it.",
            ),
            "Trend pillar (trade): averages, RSI, scans. Momentum pillar (invest): 6 and 12 months, 200-day, 52-week high.",
        ),
        Lesson(
            "Owners: promoters, insiders, big holders", "Invest",
            "People who know the business best putting in their own money is one of the strongest signals there is. Tapetide found ownership its strongest pillar out of sample.",
            listOf(
                "Promoters buying on the open market, with their own cash, matters. Gifts, transfers and ESOP sales say little.",
                "A rising promoter stake over a year is good; a falling one, especially by 3 points or more, is a warning.",
                "Takeover-code (SAST) filings appear when anyone crosses 5% and on every 2% after: funds building a stake show up here before the quarterly shareholding.",
                "Bulk and block deals show large buyers and sellers by name.",
                "Pledged promoter shares are a forced-selling risk: if the price falls, lenders sell.",
            ),
            "Owners pillar: promoter stake change, insider trades, SAST filings, bulk deals, institutions.",
        ),
        Lesson(
            "Quality, value and growth", "Invest",
            "A good business at a fair price, growing now.",
            listOf(
                "Quality: return on equity and on capital above 15–20%, held steadily, is a business that compounds. Banks are judged on ROE only.",
                "Value: P/E against the sector's own, earnings yield, and price-to-book set against ROE (a high-return business deserves a higher book multiple).",
                "Cheap and fragile is a trap: value only counts beside quality.",
                "Growth: the last twelve months and the latest quarter. Tapetide dropped three-year growth from its score because in its testing it predicted lower returns: old growth is already in the price.",
            ),
            "Quality, Value and Growth pillars, from Screener.in's figures.",
        ),
        Lesson(
            "Red flags: what can trap a buyer", "Risk",
            "Some facts outweigh any amount of good evidence.",
            listOf(
                "Surveillance (ASM/GSM): the exchange flags stocks with unusual moves; margins rise and the run-up is often thinly bought. Caps the score at 40.",
                "Pledged shares: 50% or more of promoter holding pledged caps the score at 45.",
                "F&O ban: open interest past 95% of the market-wide limit; only closing trades in its derivatives.",
                "Near the upper circuit, or a tight 5% band: the stock can freeze with you unable to exit.",
                "Heavy promoter selling, and results due within two days.",
            ),
            "Red flags multiply the score (floor 0.5) and may cap it; the report shows the score before and after.",
        ),
        Lesson(
            "Using it well", "Practice",
            "A score narrows the list; the decision and the risk are yours.",
            listOf(
                "Read the reasons, not just the number. Two 60s can be very different stocks.",
                "Decide the stop before the entry. An order block or the last swing low gives a logical one; size so that the stop costs at most 1% of capital.",
                "Check Score check every few weeks. If strong names are not beating the average, trust the score less.",
                "Log trades in the journal with the setup name: the journal report shows your own win rate and expectancy per setup.",
            ),
            "Nothing here is investment advice.",
        ),
        Lesson(
            "What this was built from", "Sources",
            "The score combines ideas from tools that publish how they work.",
            listOf(
                "order-block.com: order blocks, liquidity, and a four-point alignment rule for intraday F&O stocks.",
                "Tapetide: a 0–100 score with six weighted pillars (owners and valuation heaviest), sector-relative figures, and red flags that multiply and cap.",
                "TipRanks Smart Score: eight unrelated signals (analysts, insiders, news sentiment, technicals, fundamentals and more), missing data neutral.",
                "Trendlyne's durability, valuation and momentum scores; Tickertape's scorecards; StockEdge and Chartink scans; Sensibull's open-interest tools; Screener.in's fundamentals.",
                "Academic work on momentum, the 52-week high and post-earnings drift.",
            ),
            "Weights here are a starting point, chosen by judgement, not fitted to data.",
        ),
        Lesson(
            "How and when alerts are checked", "Alerts",
            "No server sends your alerts: this phone looks for them. With the live watch on, news and prices are checked about every minute while the market is open (less often before and after) and about every 5 minutes from 12:00 to 13:30; opening-range breakouts and the Board every 5 minutes, live scans every 10. The background sync looks about every 15 minutes whether the watch is on or off.",
            AlertType.entries.map { it.line },
            "Android can delay any of these when the phone is idle (Doze). Allow background start in Settings reduces that.",
        ),
    )
}

@Composable
fun LearnScreen(onBack: () -> Unit, modifier: Modifier = Modifier) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScreenHeader(title = "Learn the market", subtitle = "Every term explained, and what moves a stock", onBack = onBack) },
    ) { padding ->
        var signals by rememberSaveable { mutableStateOf(false) }
        var group by rememberSaveable { mutableStateOf<String?>(null) }
        var query by rememberSaveable { mutableStateOf("") }
        LazyColumn(Modifier.padding(padding).fillMaxSize().imePadding(), contentPadding = PaddingValues(bottom = 32.dp)) {
            item("tabs") {
                SegmentedControl(listOf("Glossary", "Signals"), if (signals) 1 else 0, { signals = it == 1 }, Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 6.dp))
            }
            if (!signals) {
                item("search") {
                    OutlinedTextField(query, { query = it }, label = { Text("Find a term: rsi, p/e, ebit, ipo") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = ScreenGutter, vertical = 4.dp))
                }
                // A search looks everywhere, whichever topic was being browsed.
                if (query.isBlank()) item("groups") {
                    ChipStrip {
                        NfChip("All", selected = group == null, onClick = { group = null })
                        Glossary.GROUPS.forEach { NfChip(it, selected = group == it, onClick = { group = it }) }
                    }
                }
                val found = Glossary.find(query).filter { query.isNotBlank() || group == null || it.group == group }
                if (found.isEmpty()) item("none") { Text("Nothing here is called that.", color = Chalk500, modifier = Modifier.padding(ScreenGutter)) }
                items(found, key = { "g:${it.name}" }) { TermCard(it) }
            } else items(Lessons.ALL, key = { it.title }) { lesson -> LessonCard(lesson, startOpen = lesson == Lessons.ALL.first()) }
        }
    }
}

@Composable
private fun LessonCard(lesson: Lesson, startOpen: Boolean) {
    var open by rememberSaveable(lesson.title) { mutableStateOf(startOpen) }
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = { open = !open }) {
        Eyebrow(lesson.tag, color = Accent)
        Text(lesson.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 2.dp))
        Text(lesson.what, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
        if (open) {
            lesson.points.forEach { point ->
                Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.Top) {
                    Text("•", color = Accent, modifier = Modifier.width(16.dp))
                    Text(point, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(lesson.inScore, style = MaterialTheme.typography.bodySmall, color = Chalk500, modifier = Modifier.padding(top = 10.dp))
        } else {
            Text("Tap to read", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
private fun TermCard(term: Term) {
    var open by rememberSaveable(term.name) { mutableStateOf(false) }
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = { open = !open }) {
        Eyebrow(term.group, color = Accent)
        Text("${term.name} (${term.short})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 2.dp))
        Text(term.meaning, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 6.dp))
        if (open) {
            if (term.formula.isNotEmpty()) Text(term.formula, style = NumStyle, modifier = Modifier.padding(top = 8.dp))
            for ((label, text) in listOf("Why it matters" to term.why, "What moves it" to term.drivers, "Rule of thumb" to term.rule, "Careful" to term.caveat)) {
                if (text.isEmpty()) continue
                Text(label, style = MaterialTheme.typography.labelMedium, color = Chalk500, modifier = Modifier.padding(top = 8.dp))
                Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        } else {
            Text("Tap to read", style = MaterialTheme.typography.labelSmall, color = Chalk500, modifier = Modifier.padding(top = 6.dp))
        }
    }
}
