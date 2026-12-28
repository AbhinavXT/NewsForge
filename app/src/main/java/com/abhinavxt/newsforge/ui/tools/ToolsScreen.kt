package com.abhinavxt.newsforge.ui.tools

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.market.GlobalCue
import com.abhinavxt.newsforge.ui.components.ChipStrip
import com.abhinavxt.newsforge.ui.components.EmptyState
import com.abhinavxt.newsforge.ui.components.IconBadge
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.NfChip
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.feed.SearchField
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.today.globalCueItems

enum class ToolGroup(val title: String) { MARKET("Market"), PORTFOLIO("Portfolio"), TRADING("Trading"), RESEARCH("Research") }

/** Every market tool that is not a feed, by what it is for. */
enum class Tool(val group: ToolGroup, val title: String, val blurb: String, @DrawableRes val icon: Int, val shown: Boolean = true) {
    BRIEF(ToolGroup.MARKET, "Morning brief", "Which stocks to focus on today: what happened, why, and what it could lead to", R.drawable.ic_today),
    SWINGS(ToolGroup.MARKET, "Falls and big swings", "Why today's biggest losers fell, how often they bounce, and stocks that can run 5% in a day", R.drawable.ic_swing),
    HEATMAP(ToolGroup.MARKET, "Heatmap", "The index as a map: tiles by free-float value, coloured by today's move", R.drawable.ic_heatmap),
    FLOWS(ToolGroup.MARKET, "Money flows", "FII and DII buying streaks, and which sectors are rotating in or out", R.drawable.ic_flows),
    EARNINGS(ToolGroup.MARKET, "Results season", "Who reports next, how each usually reacts, and who just reported", R.drawable.ic_calendar),
    IPOS(ToolGroup.MARKET, "IPOs", "Grey-market premiums, subscription, dates and IPO news", R.drawable.ic_ipo),
    HOLDINGS(ToolGroup.PORTFOLIO, "Holdings", "What you hold, each with its buy strength, the weakest first; alerts when one changes band", R.drawable.ic_briefcase),
    PORTFOLIO(ToolGroup.PORTFOLIO, "Portfolio X-ray", "Import a tradebook: XIRR against the Nifty, concentration, beta, tax and loss harvesting", R.drawable.ic_pie),
    FUNDS(ToolGroup.PORTFOLIO, "Funds & ETFs", "Mutual fund NAVs and returns; ETFs priced against their NAV", R.drawable.ic_pie),
    FUND_XRAY(ToolGroup.PORTFOLIO, "Inside your funds", "How much your funds repeat each other, and what you really own across funds and shares", R.drawable.ic_pie),
    KITE(ToolGroup.PORTFOLIO, "Zerodha", "Your holdings, positions and SIPs, live prices, and where a trailing stop would sit", R.drawable.ic_briefcase),
    PAPER(ToolGroup.TRADING, "Paper trading", "Virtual cash with real charges: limit orders, trailing stops, and what your trades teach you", R.drawable.ic_chart),
    AUTO_TRADER(ToolGroup.TRADING, "Auto trader", "Pretend money: tests trading rules on past prices and trades on paper those that pass, or as a trial the best that did not", R.drawable.ic_payoff),
    REPLAY(ToolGroup.TRADING, "Replay the past", "Trade a hidden stock's history one day at a time, then see if you beat holding it", R.drawable.ic_refresh),
    OPTIONS(ToolGroup.TRADING, "Option chain & payoff", "Strike-by-strike OI, IV and prices; build a spread and see its expiry payoff", R.drawable.ic_payoff),
    STRATEGY(ToolGroup.TRADING, "Strategy tester", "Test 17 trading rules on five years of any stock or a whole index, and get told when one flips", R.drawable.ic_chart),
    DELIVERY(ToolGroup.TRADING, "Delivery spikes", "Shares whose buyers took home far more than usual yesterday", R.drawable.ic_board),
    ASK(ToolGroup.RESEARCH, "Ask NewsForge", "Ask Claude or Gemini about your stocks, the market and the news; it reads the app's own data", R.drawable.ic_send),
    CHANGES(ToolGroup.RESEARCH, "What changed", "Your followed and held stocks: score, results, owners and fair value since the app last looked", R.drawable.ic_refresh),
    NOTES(ToolGroup.RESEARCH, "My notes", "Why each stock interests you, what would prove you wrong, and what the app is watching for", R.drawable.ic_bookmark),
    WORDS(ToolGroup.RESEARCH, "Words in filings", "Be told when a company's filing to NSE holds a word or phrase you choose", R.drawable.ic_search),
    LISTS(ToolGroup.RESEARCH, "My lists", "Your own lists of stocks, to scan and to filter the news by", R.drawable.ic_research),
    STRENGTH(ToolGroup.RESEARCH, "Buy strength rankings", "Every signal in one score per stock, ranked, with red flags marked", R.drawable.ic_rank),
    VALUE(ToolGroup.RESEARCH, "Cheap and rising", "Below fair value, above their average price and beating the Nifty, ranked by strength", R.drawable.ic_rank),
    COMPARE(ToolGroup.RESEARCH, "Compare", "Up to five stocks rebased to 100 on one chart, with their drawdowns", R.drawable.ic_rank),
    WEB(ToolGroup.RESEARCH, "Company web", "A graph of what a company uses, who it deals with, its results, and what each did to the price", R.drawable.ic_graph),
    INSIDERS(ToolGroup.RESEARCH, "Insiders & actions", "Promoter trades, big-holder filings, pledges, dividends and splits", R.drawable.ic_research),
    INVESTORS(ToolGroup.RESEARCH, "Big investors", "What well-known investors own, and what they bought or sold in the quarter", R.drawable.ic_briefcase),
    SCORE_CHECK(ToolGroup.RESEARCH, "Score check", "How each score band actually did 5 and 20 sessions later", R.drawable.ic_check),
    BACKTEST(ToolGroup.RESEARCH, "Backtest the score", "Two years replayed: did high scores beat low ones, which pillars worked, and tuned weights", R.drawable.ic_chart),
    LEARN(ToolGroup.RESEARCH, "Learn the market", "Glossary of every term, from RSI, MACD and P/E to EBIT, options and IPOs, and what moves a stock", R.drawable.ic_bookmark),
}

@Composable
fun ToolsScreen(
    cues: List<GlobalCue>,
    recentNames: List<String>,
    onOpen: (Tool) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by rememberSaveable { mutableStateOf("") }
    // Read once, so the chips do not reorder under the finger while the screen is leaving.
    val recent = remember { recentTools(recentNames) }
    val matches = matchingTools(query)
    val searching = query.isNotBlank()
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScreenHeader(title = "Tools", subtitle = "Scores, options, maps, filings, funds and IPOs", onBack = onBack) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            SearchField(query, { query = it }, placeholder = "Search tools", autoFocus = false)
            if (matches.isEmpty()) {
                EmptyState(R.drawable.ic_search, "No tool matches", body = "Try fewer or different words.")
            } else {
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
                    if (!searching && recent.isNotEmpty()) {
                        item(key = "recent") {
                            SectionTitle("Recent")
                            ChipStrip { recent.forEach { NfChip(it.title, selected = false, onClick = { onOpen(it) }) } }
                        }
                    }
                    for ((group, tools) in matches.groupBy { it.group }) {
                        item(key = "title-${group.name}") { SectionTitle(group.title, count = tools.size) }
                        items(tools, key = { it.name }) { tool ->
                            ToolRow(tool) { onOpen(tool) }
                        }
                    }
                    // After the tools, so the list does not jump down when the quotes arrive.
                    if (!searching) globalCueItems(cues)
                }
            }
        }
    }
}

/** One tool as a row, here and on the research home. */
@Composable
internal fun ToolRow(tool: Tool, onClick: () -> Unit) {
    NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = onClick) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(tool.icon, Accent)
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                Text(tool.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Text(tool.blurb, style = MaterialTheme.typography.labelSmall, color = Chalk500)
            }
            Icon(painterResource(R.drawable.ic_chevron_right), contentDescription = null, tint = Chalk500)
        }
    }
}
