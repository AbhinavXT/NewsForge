package com.abhinavxt.newsforge.ui.learn

/** One ratio, tool or word: what it says, how it is worked out, and where it misleads. A blank part is not shown. */
data class Term(
    val group: String, val name: String, val short: String, val formula: String, val meaning: String,
    val why: String = "", val drivers: String = "", val rule: String, val caveat: String,
)

object Glossary {
    /** Terms holding [query], those called it first: "pe" has to lead with P/E, not every "per". */
    fun find(query: String): List<Term> {
        val q = plain(query)
        if (q.isEmpty()) return ALL
        return ALL.mapNotNull { term ->
            val names = listOf(term.name) + term.short.split(',', '·')
            val rank = when {
                names.any { plain(it) == q } -> 0
                names.any { name -> plain(name).startsWith(q) || name.split(' ').any { plain(it).startsWith(q) } } -> 1
                q.length < MIN_INSIDE -> null
                names.any { q in plain(it) } || q in plain(term.group) -> 2
                q in plain(term.meaning) -> 3
                else -> null
            }
            rank?.let { it to term }
        }.sortedBy { it.first }.map { it.second }
    }

    private fun plain(text: String) = text.lowercase().filter { it.isLetterOrDigit() }

    /** Shorter than this, a match inside a word is chance. */
    private const val MIN_INSIDE = 3

    private val RATIOS = listOf(
        Term(
            "Profitability & returns", "Return on Equity", "ROE",
            "ROE = Net Profit / Shareholders’ Equity",
            "How much profit the company generates for every rupee of shareholder capital (equity + retained reserves). It is the headline measure of how effectively owners’ money is put to work.",
            "Sustained high ROE is the single strongest signal of a quality business — it compounds book value quickly. A company that earns 25% on equity and reinvests it grows intrinsic value far faster than one earning 10%.",
            "Net margin, Asset turnover, Financial leverage",
            ">15% is good, >20% excellent (Indian context). But check WHY: the DuPont split shows whether it comes from margins, efficiency, or just debt.",
            "Leverage inflates ROE. A highly indebted firm can show a great ROE that is really just borrowed risk. Also distorted by buybacks and by low/negative equity.",
        ),
        Term(
            "Profitability & returns", "Return on Capital Employed", "ROCE",
            "ROCE = EBIT / (Total Equity + Total Debt) [capital employed]",
            "Pre-tax operating return on ALL long-term capital, debt and equity together. Unlike ROE it is capital-structure-neutral, so you can compare a debt-heavy firm with a debt-free one fairly.",
            "The cleanest read on core business quality. If ROCE comfortably exceeds the cost of that capital, the company creates value every year it reinvests; if not, growth destroys value.",
            "Operating margin (EBIT), Capital turnover, Asset intensity",
            "ROCE > cost of capital (~12–14% in India) is the value-creation line. >20% is a strong, capital-light business.",
            "Everyone defines \"capital employed\" differently (some exclude cash, some use net debt). Compare one source's figures with each other, not across sources.",
        ),
        Term(
            "Profitability & returns", "Return on Assets", "ROA",
            "ROA = Net Profit / Total Assets",
            "Profit per rupee of total assets, regardless of how those assets were financed. Shows raw asset productivity.",
            "Useful for asset-heavy businesses and for comparing banks/NBFCs. A widening gap between ROE and ROA reveals how much leverage is doing the work.",
            "Net margin, Asset turnover",
            "Varies hugely by industry — compare within a sector, not across.",
            "For financials, assets are the balance sheet itself, so ROA looks tiny (~1–2% is good for a bank).",
        ),
        Term(
            "Profitability & returns", "Return on Invested Capital", "ROIC",
            "ROIC = NOPAT / Invested Capital (NOPAT = EBIT × (1 − tax))",
            "After-tax operating return on the capital actually invested in operations (excludes excess cash). Damodaran’s preferred quality gauge.",
            "ROIC minus WACC (the \"economic spread\") is the truest test of a moat. A persistent positive spread is what separates compounders from commodity businesses.",
            "After-tax operating margin, Invested-capital turnover",
            "ROIC consistently > WACC = value creation. A wide, durable spread implies a competitive advantage.",
            "Sensitive to how invested capital and tax are computed; use multi-year averages to smooth cyclicality.",
        ),
        Term(
            "Profitability & returns", "Operating / EBITDA / Net Margin", "OPM · margins",
            "OPM = Operating Profit / Sales · Net margin = Net Profit / Sales",
            "What fraction of every rupee of sales survives as profit at each level — operating (before interest/tax), EBITDA (before D&A too), and net (bottom line).",
            "Margins reveal pricing power and cost discipline. Rising margins usually mean a strengthening moat or operating leverage; falling margins warn of competition or cost inflation.",
            "Pricing power, Cost structure, Scale / operating leverage, Product mix",
            "Trend matters more than level. Stable-or-rising margins over years beat a high but eroding one.",
            "EBITDA ignores real costs (capex, working capital). \"EBITDA is not cash flow\" — Damodaran’s constant warning.",
        ),
        Term(
            "Valuation multiples", "Price-to-Earnings", "P/E",
            "P/E = Price / EPS (or Market Cap / Net Profit)",
            "Rupees the market pays today for one rupee of annual earnings. The most quoted valuation multiple.",
            "A quick gauge of how much growth and quality the market has already priced in. Comparing a firm’s P/E to its own history, peers, and growth rate frames whether expectations are cheap or demanding.",
            "Expected growth, Return quality (ROE), Risk / cost of equity, Payout",
            "A \"justified\" P/E rises with growth and ROE, and falls with risk. Low P/E is only cheap if growth and returns hold up.",
            "Meaningless when earnings are near zero, negative, or one-off-distorted. Never use P/E alone.",
        ),
        Term(
            "Valuation multiples", "PEG ratio", "PEG",
            "PEG = P/E / earnings growth rate (%)",
            "P/E normalised by growth — an attempt to compare fast and slow growers on one scale.",
            "A rough shortcut: PEG ~1 is often treated as \"fairly priced for its growth,\" <1 as potentially cheap.",
            "P/E, Sustainable growth",
            "PEG < 1 with durable growth is the classic GARP screen.",
            "Crude — it assumes a linear P/E–growth link and ignores risk and how long growth lasts. Easy to game with optimistic growth.",
        ),
        Term(
            "Valuation multiples", "Price-to-Book", "P/B",
            "P/B = Price / Book Value per Share",
            "Market value versus accounting net worth. How much premium (or discount) to balance-sheet equity you pay.",
            "Central for banks, NBFCs, and asset-heavy firms where book value is economically meaningful. Ties directly to ROE via the justified-P/B model.",
            "ROE vs cost of equity, Growth, Risk",
            "Justified P/B = (ROE − g)/(r − g). A firm earning above its cost of equity deserves P/B > 1.",
            "Book value is an accounting figure — distorted by intangibles, buybacks, write-offs, and inflation. Weak for asset-light businesses.",
        ),
        Term(
            "Valuation multiples", "EV / EBITDA", "EV/EBITDA",
            "EV = Market Cap + Debt − Cash · ratio = EV / EBITDA",
            "Capital-structure-neutral price tag: the whole enterprise’s value against its pre-financing operating cash proxy.",
            "Lets you compare firms with different debt loads and tax situations, and is favoured in M&A and for capital-intensive sectors.",
            "Growth, Margins, Reinvestment needs, Risk",
            "Compare within an industry. Lower can be cheaper — if growth and returns are comparable.",
            "EBITDA overstates cash for capex-heavy firms; EV needs an accurate debt and cash figure.",
        ),
        Term(
            "Valuation multiples", "Dividend & Earnings Yield", "yield",
            "Dividend yield = DPS / Price · Earnings yield = EPS / Price (= 1 / P/E)",
            "The cash return you collect (dividend yield) and the total earnings you own per rupee invested (earnings yield).",
            "Earnings yield vs the bond yield is a fast valuation sanity check (the \"Fed model\" idea). Dividend yield matters for income and signals management confidence.",
            "Payout policy, Price, Profitability",
            "Earnings yield well above the risk-free rate hints at value (or at risk the market sees).",
            "A very high dividend yield can be a falling price in disguise, or an unsustainable payout.",
        ),
        Term(
            "Growth", "YoY growth", "YoY",
            "YoY % = (This period − Same period last year) / Same period last year × 100",
            "Change versus the SAME period a year ago — the standard way to read quarterly or annual results without seasonal noise.",
            "The pulse of the business. Accelerating YoY revenue/profit is what re-rates a stock; decelerating growth de-rates it even if absolute numbers are high.",
            "Volume, Price/realisation, New products or markets, Base effect",
            "Compare like-for-like periods (Q2 vs Q2). Watch the trend of the growth rate, not just one print.",
            "A low base can flatter YoY; a one-off last year can distort it. Cross-check with QoQ and multi-year CAGR.",
        ),
        Term(
            "Growth", "CAGR", "CAGR",
            "CAGR = (End / Start)^(1 / years) − 1",
            "The smooth, constant annual rate that would take a value from its start to its end over N years — the honest way to summarise multi-year growth.",
            "Strips out year-to-year lumpiness so you can judge the real long-run trajectory of sales, profit, or EPS. The fair-value sums here use it.",
            "Reinvestment × ROIC, End-market growth, Market-share gains",
            "Use 5-year (or full-cycle) CAGR of sales, EBIT, and EPS together — divergence between them is informative.",
            "Only reflects endpoints, so cyclical start/end years mislead. Negative or zero start values make it undefined.",
        ),
        Term(
            "Growth", "Sustainable growth rate", "g = ROE × retention",
            "g = ROE × (1 − payout ratio)",
            "The rate a company can grow from internally generated funds alone, without new equity — profits retained and reinvested at its ROE.",
            "Anchors realistic long-run growth in valuation. Growth claimed above this must be funded by debt or dilution, or justified by rising returns.",
            "ROE, Retention (1 − payout)",
            "If assumed growth > ROE × retention for long, be skeptical — it needs external capital.",
            "Assumes ROE and payout stay constant; both drift over time.",
        ),
        Term(
            "Per-share", "Earnings per Share", "EPS",
            "EPS = Net Profit / Shares outstanding",
            "Profit attributable to each share — the denominator of P/E and the driver of most earnings-based valuation.",
            "Long-run share price tends to track EPS growth. Whether EPS grows via real profit or via buybacks tells you a lot.",
            "Net profit, Share count (buybacks / dilution)",
            "Prefer diluted EPS; watch EPS growth vs net-profit growth to catch dilution.",
            "Easily managed by one-offs, tax changes, and buybacks. Use normalised/trailing figures.",
        ),
        Term(
            "Per-share", "Book Value per Share", "BVPS",
            "BVPS = Shareholders’ Equity / Shares outstanding",
            "Accounting net worth backing each share.",
            "The base for P/B and for the justified-P/B and Graham-number valuations. Growth in BVPS is retained-earnings compounding in action.",
            "Retained earnings, Buybacks, Revaluations / write-offs",
            "Rising BVPS + high ROE = a compounding machine.",
            "Historic-cost accounting; understates intangible-rich firms, overstates ones with stale assets.",
        ),
        Term(
            "Leverage & solvency", "Debt-to-Equity", "D/E",
            "D/E = Total Debt / Shareholders’ Equity",
            "How much borrowed money the company uses per rupee of owners’ capital.",
            "The core leverage/risk gauge. Debt magnifies both returns and losses; high D/E raises the odds of distress in a downturn.",
            "Borrowings, Equity base, Business cyclicality",
            "<0.5 is comfortable for most non-financials; near 0 is very safe. Judge against cash flows, not a fixed number.",
            "Sensible levels are industry-specific (utilities/financials run high by design). Off-balance-sheet debt hides here.",
        ),
        Term(
            "Leverage & solvency", "Interest coverage", "ICR",
            "Interest coverage = EBIT / Interest expense",
            "How many times operating profit covers the interest bill — the ability to service debt from earnings.",
            "A fast solvency check. Thin coverage means little cushion; a small profit dip can threaten debt payments.",
            "EBIT, Interest cost, Debt load",
            ">3× is reasonably safe, <1.5× is a red flag.",
            "Uses accrual EBIT, not cash; pair with cash-flow coverage for a real picture.",
        ),
        Term(
            "Leverage & solvency", "Current & Quick ratio", "liquidity",
            "Current = Current Assets / Current Liabilities · Quick = (CA − Inventory) / CL",
            "Short-term solvency: can the firm meet obligations due within a year? Quick ratio is the stricter version excluding inventory.",
            "Liquidity crunches, not just losses, kill companies. These flag whether near-term bills are covered.",
            "Working-capital management, Cash, Inventory & receivables",
            "Current ~1.5–3 is healthy; <1 warrants a closer look. Quick >1 is comfortable.",
            "Too high can mean idle, poorly deployed capital. Industry norms vary widely.",
        ),
        Term(
            "Efficiency", "Asset turnover", "turnover",
            "Asset turnover = Sales / Total Assets",
            "How much revenue each rupee of assets generates — capital efficiency.",
            "One of the two levers of ROA/ROE (with margin). Asset-light, high-turnover models can earn great returns on thin margins.",
            "Business model (light vs heavy), Utilisation, Working-capital discipline",
            "Higher is better within an industry; compare to peers.",
            "Old, depreciated assets inflate turnover; capex cycles distort it.",
        ),
        Term(
            "Efficiency", "Cash conversion cycle", "CCC",
            "CCC = Inventory days + Receivable days − Payable days",
            "How long cash is tied up in operations between paying suppliers and collecting from customers.",
            "A shrinking CCC frees cash and often signals operational strength or bargaining power; a negative CCC (paid before you pay) is a hallmark of strong franchises.",
            "Inventory management, Credit terms to customers, Terms from suppliers",
            "Lower (or negative) is better. Watch the trend across years.",
            "Seasonal businesses swing it; compare same-period figures.",
        ),
        Term(
            "Cash flow", "Free Cash Flow", "FCF · FCFF · FCFE",
            "FCFF = NOPAT + D&A − Capex − ΔWorking Capital · FCFE = FCFF − net interest×(1−t) − net debt repaid",
            "Actual cash left after keeping the business running and investing to sustain it. FCFF is to the whole firm; FCFE is to equity holders.",
            "This is what a business is ultimately worth — the cash it can return. Damodaran: value is the present value of expected cash flows, not earnings. Profits can be accounting fiction; cash is harder to fake.",
            "Operating profit, Capex intensity, Working-capital changes, Taxes",
            "Persistent FCF > net profit is a quality sign; chronic capex/working-capital drains are a warning.",
            "Lumpy year to year (capex cycles). Normalise over several years before valuing.",
        ),
        Term(
            "Cash flow", "Operating cash flow", "OCF / CFO",
            "OCF = Net Profit + non-cash items ± working-capital changes",
            "Cash generated by core operations before investing and financing — the top of the cash-flow statement.",
            "The reality check on reported profit. Profit that never becomes operating cash is a classic accounting red flag.",
            "Profitability, Working-capital discipline",
            "OCF should track (and ideally exceed) net profit over time.",
            "Can be flattered by stretching payables or squeezing inventory temporarily.",
        ),
        Term(
            "Valuation concepts", "Intrinsic value & DCF", "DCF",
            "Value = Σ CFₜ / (1+r)ᵗ + Terminal Value / (1+r)ⁿ",
            "What a business is really worth: the present value of the cash it will generate over its life, discounted for time and risk. A DCF makes those assumptions explicit.",
            "The anchor of value investing. Comparing intrinsic value to price gives you the margin of safety and removes the need to rely on the market’s mood.",
            "Cash-flow growth, Discount rate (risk), Reinvestment, Terminal value",
            "Garbage in, garbage out — the output is only as good as the growth, margin, and discount-rate inputs. Stress-test them.",
            "Terminal value often dominates (>60% of the total), so small terminal-growth/discount changes swing the answer hugely.",
        ),
        Term(
            "Valuation concepts", "Margin of safety", "MoS",
            "MoS = (Intrinsic value − Price) / Intrinsic value",
            "The discount of price to your estimate of worth — Graham’s buffer against error and bad luck.",
            "Because every valuation is uncertain, buying well below intrinsic value protects you when your assumptions prove optimistic. It is the core discipline of value investing.",
            "Intrinsic-value estimate, Market price",
            "Demand a bigger margin (30–50%) for riskier or harder-to-forecast businesses.",
            "A large apparent MoS may just mean your intrinsic estimate is wrong — the market may know something.",
        ),
        Term(
            "Valuation concepts", "Cost of capital (WACC / rₑ)", "discount rate",
            "rₑ = R_f + β × ERP · WACC = wₑ·rₑ + w_d·r_d·(1−t)",
            "The return investors require for the risk taken — the rate future cash flows are discounted at. Cost of equity from CAPM; WACC blends equity and after-tax debt.",
            "The price of risk in a valuation. A higher discount rate means the market demands more compensation, lowering present value. Small changes move intrinsic value a lot.",
            "Risk-free rate, Beta / business risk, Equity risk premium, Debt mix & cost",
            "In India, rₑ often lands ~11–14%. Use a rate that reflects the specific business’s risk, not a generic one.",
            "Beta is noisy and backward-looking; Damodaran often prefers bottom-up/industry betas and total-risk adjustments.",
        ),
        Term(
            "Valuation concepts", "Terminal value & growth", "TV",
            "TV = CFₙ₊₁ / (r − g) [Gordon growth]",
            "The value of all cash flows beyond the explicit forecast, capitalised as a perpetuity growing at a modest rate g.",
            "Usually the majority of a DCF’s value, so the terminal assumptions deserve the most scrutiny.",
            "Terminal growth g, Discount rate r, Steady-state cash flow",
            "Cap g at (or below) long-run nominal GDP / the risk-free rate — no company outgrows the economy forever.",
            "As g approaches r the formula explodes toward infinity — the classic Gordon-growth trap.",
        ),
        Term(
            "Valuation concepts", "Graham Number & revised value", "Graham",
            "Graham No. = √(22.5 × EPS × BVPS) · Revised V = EPS × (8.5 + 2g) × 4.4 / Y",
            "Benjamin Graham’s quick fair-value rules of thumb — the first a conservative floor blending earnings and book value, the second a growth- and bond-yield-adjusted estimate.",
            "Fast, transparent sanity checks that need no forecasting. Useful as a cross-reference against a DCF, especially for stable, tangible businesses.",
            "EPS, Book value, Expected growth, Bond yield",
            "Treat as a floor / cross-check, not a target. Best for mature, asset-backed firms.",
            "Break down for asset-light, high-growth, or loss-making companies (negative EPS/BVPS makes them undefined).",
        ),
        Term(
            "Valuation concepts", "Economic moat", "moat",
            "Signal: durable ROIC − WACC spread",
            "A structural competitive advantage that protects returns from competition — brands, network effects, switching costs, cost advantages, or regulation.",
            "Moats are what let high ROIC persist instead of being competed away. They are the real justification for premium multiples and long growth runways.",
            "Brand / pricing power, Network effects, Switching costs, Scale / cost edge",
            "Look for high AND stable ROIC/ROCE over a full cycle — durability is the moat’s fingerprint.",
            "Moats erode; past persistence doesn’t guarantee future. Test whether the advantage is widening or narrowing.",
        ),
    )

    val ALL: List<Term> = GlossaryMarket.ALL + RATIOS

    val GROUPS: List<String> = ALL.map { it.group }.distinct()
}
