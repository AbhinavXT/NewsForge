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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.abhinavxt.newsforge.R
import com.abhinavxt.newsforge.core.market.GlobalCue
import com.abhinavxt.newsforge.ui.components.IconBadge
import com.abhinavxt.newsforge.ui.components.NfCard
import com.abhinavxt.newsforge.ui.components.ScreenGutter
import com.abhinavxt.newsforge.ui.components.ScreenHeader
import com.abhinavxt.newsforge.ui.components.SectionTitle
import com.abhinavxt.newsforge.ui.theme.Accent
import com.abhinavxt.newsforge.ui.theme.Chalk500
import com.abhinavxt.newsforge.ui.today.globalCueItems

/** Every market tool that is not a feed, in one list. */
enum class Tool(val title: String, val blurb: String, @DrawableRes val icon: Int) {
    ASK("Ask NewsForge", "Ask Claude about your stocks, the market and the news; it reads the app's own data", R.drawable.ic_send),
    BRIEF("Morning brief", "Which stocks to focus on today: what happened, why, and what it could lead to", R.drawable.ic_today),
    TICKERFORGE("TickerForge", "Backtester, scanner, journal, valuation and Kite charts, running on this phone", R.drawable.ic_chart),
    PORTFOLIO("Portfolio X-ray", "Import a tradebook: XIRR against the Nifty, concentration, beta, tax and loss harvesting", R.drawable.ic_bookmark),
    WEB("Company web", "A graph of what a company uses, who it deals with, its results, and what each did to the price", R.drawable.ic_globe),
    FLOWS("Money flows", "FII and DII buying streaks, and which sectors are rotating in or out", R.drawable.ic_globe),
    PAPER("Paper trading", "Virtual cash with real charges: limit orders, trailing stops, and what your trades teach you", R.drawable.ic_chart),
    REPLAY("Replay the past", "Trade a hidden stock's history one day at a time, then see if you beat holding it", R.drawable.ic_chart),
    STRENGTH("Buy strength rankings", "Every signal in one score per stock, ranked, with red flags marked", R.drawable.ic_rank),
    SWINGS("Falls and big swings", "Why today's biggest losers fell, how often they bounce, and stocks that can run 5% in a day", R.drawable.ic_chart),
    HOLDINGS("Holdings", "What you hold, each with its buy strength, the weakest first; alerts when one changes band", R.drawable.ic_bookmark),
    BACKTEST("Backtest the score", "Two years replayed: did high scores beat low ones, which pillars worked, and tuned weights", R.drawable.ic_chart),
    SCORE_CHECK("Score check", "How each score band actually did 5 and 20 sessions later", R.drawable.ic_research),
    LEARN("What moves a stock", "Alignment, order blocks, open interest, news, results, owners: how each works", R.drawable.ic_bookmark),
    OPTIONS("Option chain & payoff", "Strike-by-strike OI, IV and prices; build a spread and see its expiry payoff", R.drawable.ic_chart),
    HEATMAP("Heatmap", "The index as a map: tiles by free-float value, coloured by today's move", R.drawable.ic_board),
    COMPARE("Compare", "Up to five stocks rebased to 100 on one chart, with their drawdowns", R.drawable.ic_rank),
    EARNINGS("Results season", "Who reports next, how each usually reacts, and who just reported", R.drawable.ic_calendar),
    INSIDERS("Insiders & actions", "Promoter trades, big-holder filings, pledges, dividends and splits", R.drawable.ic_research),
    FUNDS("Funds & ETFs", "Mutual fund NAVs and returns; ETFs priced against their NAV", R.drawable.ic_bookmark),
    IPOS("IPOs", "Grey-market premiums, subscription, dates and IPO news", R.drawable.ic_ipo),
}

@Composable
fun ToolsScreen(
    cues: List<GlobalCue>,
    onOpen: (Tool) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { ScreenHeader(title = "Tools", subtitle = "Scores, options, maps, filings, funds and IPOs", onBack = onBack) },
    ) { padding ->
        LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "tools-title") { SectionTitle("Tools", count = Tool.entries.size) }
            items(Tool.entries, key = { it.name }) { tool ->
                NfCard(Modifier.padding(horizontal = ScreenGutter, vertical = 4.dp), onClick = { onOpen(tool) }) {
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
            // After the tools, so the list does not jump down when the quotes arrive.
            globalCueItems(cues)
        }
    }
}
