package com.abhinavxt.newsforge.ui.learn

/**
 * Every market word that is not a company ratio, those being in [Glossary]. Rates and exchange
 * rules change, so an entry names the thing and says where to check rather than quoting a figure
 * that will go out of date.
 */
internal object GlossaryMarket {
    private class Group(val name: String) {
        val terms = ArrayList<Term>()

        fun term(name: String, short: String, meaning: String, rule: String = "", caveat: String = "", formula: String = "") {
            terms += Term(this.name, name, short, formula, meaning, rule = rule, caveat = caveat)
        }
    }

    private fun group(name: String, fill: Group.() -> Unit): List<Term> = Group(name).apply(fill).terms

    private val BASICS = group("Market basics") {
        term("Share", "stock, equity", "A small piece of ownership in a company. Owners share in its profits through dividends and a rising price, and can vote on big decisions.", caveat = "Shareholders are paid last if a company fails, after lenders and suppliers.")
        term("NSE and BSE", "stock exchanges", "India's two main stock exchanges, where buyers and sellers are matched. Most large companies are listed on both, and NSE handles most of the trading.", caveat = "The same share can differ by a few paise between the two.")
        term("SEBI", "the regulator", "The Securities and Exchange Board of India. It makes and enforces the rules for exchanges, brokers, funds and listed companies.")
        term("Nifty 50 and Sensex", "indices", "An index is a basket of shares that stands for the market. The Nifty 50 follows 50 large NSE companies, the Sensex 30 on the BSE.", "Compare your own returns with an index. If you cannot beat it over years, an index fund does the job for less work.", "Bigger companies weigh more, so a few names can move the index while most shares go the other way.")
        term("Large, mid and small cap", "company size", "Companies ranked by market value. In India the largest 100 are large caps, the next 150 are mid caps and the rest are small caps.", "Smaller companies can grow faster, but fall harder and are more difficult to sell in a bad market.")
        term("Bull and bear market", "the mood", "A bull market is a long rise, a bear market a long fall. A fall of 20% from the peak is the usual line for a bear market; 10% is called a correction.")
        term("Demat account", "where shares are held", "Holds your shares electronically with a depositary, NSDL or CDSL. Your broker places the orders, but the shares sit in your demat account.", caveat = "Check your holdings on the depositary's own statement now and then, not only in the broker's app.")
        term("Settlement", "T+1", "When shares and money actually change hands. T+1 means one working day after the trade.", "Shares bought today normally reach your demat account the next working day.")
        term("Bid, ask and spread", "the two prices", "The bid is the highest price a buyer offers now, the ask the lowest a seller accepts. The gap between them is the spread.", "A narrow spread means a share is easy to trade. A wide one is a hidden cost each time you buy and sell.", formula = "Spread = Ask − Bid")
        term("Liquidity", "how easily it trades", "How much can be bought or sold without moving the price. It shows in high volume and a narrow spread.", "Keep a position small against the stock's usual daily volume.", "It disappears just when everyone wants to sell.")
        term("Volume", "shares traded", "How many shares changed hands in a period.", "A move on well above normal volume is more believable than one on thin volume.")
        term("Delivery percentage", "taken home", "The share of the day's volume that buyers kept rather than sold again the same day.", "High delivery on a rising day hints at buying to hold. On a falling day it can be holders getting out.", "What is normal differs by stock, so compare it with its own past.", "Delivered shares / Shares traded × 100")
        term("Circuit limits", "price bands", "The furthest a price may move in a day. At the upper circuit there are often no sellers, at the lower no buyers. The whole market also halts after very large index moves.", caveat = "In a lower circuit you may not be able to sell at all, and a stop-loss does not help.")
        term("Pre-open session", "before 9:15", "A short window before trading in which orders are collected and one opening price is worked out.", "It shows how the market takes overnight news, before normal trading starts.")
        term("Gap up and gap down", "opening jump", "When a share opens well above or below the previous close, usually on news that came while the market was shut.", caveat = "A gap jumps over stop-losses, so the loss can be larger than planned.")
        term("52-week high and low", "year's range", "The highest and lowest price of the last year.", "Shares near their high have often gone on doing better than those far below it.", "A share at its low is not cheap for that reason alone.")
        term("Face value", "nominal value", "The fixed value printed on a share, such as ₹1, ₹2 or ₹10. It has nothing to do with the market price.", "Dividends are often quoted as a percentage of it: 500% on a ₹2 share is ₹10.")
        term("Free float", "tradable shares", "The shares that can actually trade, leaving out those held by promoters and other locked-in owners.", "Indices weigh companies by free float. A small float can make the price jumpy.")
        term("Volatility", "how much it swings", "How widely a price moves around its average.", "Hold less of a share that swings more, so that each position risks about the same.", "It measures movement in both directions, not only losses.")
        term("Beta", "β", "How much a share tends to move when the market moves. A beta of 1.5 has meant about 1.5% for each 1% in the index.", "Above 1 swings more than the market, below 1 less.", "It comes from the past and changes over time.", "Covariance(share, index) / Variance(index)")
        term("India VIX", "fear gauge", "The swing the market expects in the Nifty over the next 30 days, worked out from option prices.", "It usually rises when the market falls. High readings mean options are expensive.", "It says how much, not which way.")
        term("Market breadth", "advance and decline", "How many shares rose against how many fell.", "An index rising while most shares fall is standing on a few names.", formula = "Advance–decline ratio = Shares up / Shares down")
        term("Sector rotation", "money moving about", "Money leaving some industries for others as the economy or interest rates change.", "A strong share in a strong sector has the wind behind it.")
        term("Cyclical and defensive", "types of business", "Cyclicals such as metals, cars and property rise and fall with the economy. Defensives such as medicines and daily goods sell in any year.", caveat = "A cyclical often looks cheapest on P/E when its profits are at their peak.")
    }

    private val ORDERS = group("Orders and trading") {
        term("Market order", "buy now", "Buys or sells at once at the best price available.", "Fine for large, busy shares.", "In a thin share it can fill far from the price you saw.")
        term("Limit order", "name your price", "Fills only at your price or better.", "Use it for thinly traded shares and at the open.", "It may never fill.")
        term("Stop-loss", "SL", "An order that sells if the price falls to a level you set, to cap a loss.", "Decide it before you buy, and place it where your reason for buying would be wrong.", "It can fill below your level in a fast fall or a gap.")
        term("Trailing stop", "moving stop", "A stop that follows the price up but never comes down.", "It lets a winner run while protecting part of the gain.", "Set too close, ordinary swings will sell you out.")
        term("Target", "take profit", "The price at which you plan to sell with a gain.")
        term("GTT order", "good till triggered", "An order that waits with the broker for days or months until your price is reached.", caveat = "It places an order when triggered, and that order can still fail to fill.")
        term("Intraday and delivery", "MIS and CNC", "Intraday trades are closed the same day. Delivery means you take the shares into your demat account.", "Charges and taxes differ, and intraday positions left open are squared off by the broker.")
        term("Short selling", "selling first", "Selling shares you do not own, to buy them back lower.", caveat = "A price can rise without limit, so the loss can be larger than the money you put in. In the cash market it must be closed the same day.")
        term("Margin and leverage", "borrowed size", "Trading a larger position than your own money allows, using funds from the broker.", caveat = "It multiplies losses as well as gains. At 5 times, a 20% move against you takes everything.")
        term("Margin call", "add money", "A demand from the broker for more money when losses eat into your margin. If you do not pay, positions are sold.")
        term("Slippage", "price slip", "The difference between the price you expected and the price you got.", "Count it in any test of a strategy, as frequent trading multiplies it.")
        term("Position sizing", "how much to buy", "Choosing the number of shares so that a loss stays small.", "Many traders risk about 1% of their money on one trade.", formula = "Shares = Money at risk / (Entry − Stop)")
        term("Risk to reward", "R:R", "What you stand to lose against what you hope to gain.", "At 1:2 you break even by being right one time in three, before charges.", formula = "(Target − Entry) / (Entry − Stop)")
        term("Expectancy", "average result", "What a method makes or loses per trade on average.", "It must be above zero after charges. A high win rate alone proves nothing.", "It needs many trades to mean much.", "Win % × Average win − Loss % × Average loss")
        term("Drawdown", "fall from the peak", "How far your money has fallen from its highest point.", "A 50% fall needs a 100% gain to recover.", formula = "(Peak − Now) / Peak × 100")
        term("Backtest", "test on the past", "Running a trading rule on old prices to see how it would have done.", "Judge it on years it was not tuned on, after charges.", "Try enough rules and one will look brilliant by luck.")
        term("Paper trading", "pretend money", "Practising with live prices and no real money.", caveat = "It leaves out the hard part, which is how you behave when the money is yours.")
        term("Bulk and block deals", "large trades", "Bulk deals are trades of more than 0.5% of a company's shares by one party in a day. Block deals are large trades agreed in a special window. Both are published with names.", "Look at who bought and who sold, not just the size.")
    }

    private val CHARTS = group("Charts and patterns") {
        term("Candlestick", "OHLC", "One bar showing the open, high, low and close of a period. The thick body runs from open to close, and thin wicks reach the high and low.", "Long lower wicks show buyers stepping in, long upper wicks sellers.")
        term("Support and resistance", "floor and ceiling", "Support is a price where falls have stopped before, resistance one where rises have.", "Once broken, one often turns into the other.", "They are zones, not exact lines, and all of them break in the end.")
        term("Trend", "the direction", "An uptrend makes higher highs and higher lows, a downtrend lower highs and lower lows.", "Trading with the trend is easier than calling its end.")
        term("Breakout", "leaving a range", "A move beyond a price that had held it back.", "It is more convincing with high volume and a close beyond the level.", "Many fail and fall back inside, which is called a false breakout.")
        term("Consolidation", "moving sideways", "A spell in which the price stays in a narrow range while buyers and sellers balance.")
        term("Pullback", "a dip in a trend", "A short move against the main trend.", caveat = "Every reversal begins by looking like a pullback.")
        term("Doji", "indecision", "A candle whose open and close are nearly the same.", "After a long move it hints that the push is tiring. Wait for the next candle to confirm.")
        term("Hammer and shooting star", "wick candles", "A hammer has a long lower wick after a fall. A shooting star has a long upper wick after a rise.", "They hint at a turn when they appear at support or resistance.", "Alone they are weak evidence.")
        term("Engulfing candle", "a takeover", "A candle whose body covers the whole body of the one before, in the other direction.", "It matters more after a clear trend and on high volume.")
        term("Double top and double bottom", "M and W", "The price fails twice at about the same high, or holds twice at about the same low.", "It is complete only when the level in between breaks.")
        term("Head and shoulders", "three peaks", "A high peak between two lower ones, seen as the end of an uptrend. Upside down it marks the end of a fall.", "It counts when the line joining the lows breaks.", "Easy to imagine where it does not exist.")
        term("Flags and triangles", "pauses", "Small shapes in which the price narrows after a strong move, often before it goes on the same way.")
        term("Cup and handle", "rounded base", "A rounded fall and recovery, then a small dip, then a break to new highs.")
        term("Fibonacci retracement", "38.2, 50, 61.8", "Levels that mark how much of a move has been given back, used to guess where a pullback may end.", caveat = "They work partly because many people watch them. The evidence is thin.")
        term("Order block", "demand and supply zone", "The last opposite candle before a sharp move, taken as a place where large orders sat.", "Price often reacts when it first comes back.", "A reading of the chart, not a record of real orders.")
        term("Fair value gap", "FVG", "A gap left between the first and third of three candles in a fast move, which the price often comes back to fill.")
    }

    private val INDICATORS = group("Indicators") {
        term("Simple moving average", "SMA", "The average closing price of the last n days, redrawn each day.", "Above a rising 200-day average is a long uptrend, above the 50-day a medium one.", "It follows the price, so it turns late.", "Sum of last n closes / n")
        term("Exponential moving average", "EMA", "A moving average that gives recent prices more weight, so it turns sooner than the simple one.", "Traders often use 9, 20 and 50 days.", "Quicker also means more false turns.", "Close × k + Previous EMA × (1 − k), k = 2 / (n + 1)")
        term("Golden cross and death cross", "50 and 200", "The 50-day average crossing above the 200-day is a golden cross, crossing below it a death cross.", caveat = "By the time it shows, much of the move is over.")
        term("Relative Strength Index", "RSI", "How strong recent gains are against recent losses, from 0 to 100, usually over 14 days.", "Above 70 is called overbought, below 30 oversold. In a strong uptrend it can sit between 50 and 80 for months.", "Overbought does not mean about to fall. Not to be confused with strength against the index.", "100 − 100 / (1 + Average gain / Average loss)")
        term("MACD", "12, 26, 9", "The gap between a fast and a slow EMA, with a signal line that is the 9-day average of that gap. It shows whether momentum is building or fading.", "Crossing above the signal line leans bullish. Above zero means the fast average is above the slow one.", "Gives many false signals in a sideways market.", "MACD = EMA 12 − EMA 26, Histogram = MACD − Signal")
        term("Bollinger Bands", "20, 2σ", "A 20-day average with a band two standard deviations above and below. The bands widen when the price swings more.", "A tight squeeze often comes before a large move, in either direction.", "Touching the upper band is not a signal to sell: strong trends ride along it.", "SMA 20 ± 2 × Standard deviation")
        term("Average True Range", "ATR", "The usual size of a day's move in rupees, gaps included.", "A stop 2 to 3 ATRs away sits outside ordinary swings.", "It says how much, not which way.", "Average of max(High − Low, |High − Previous close|, |Low − Previous close|)")
        term("Average Directional Index", "ADX", "How strong a trend is, from 0 to 100, whichever way it points.", "Above 25 is a trend, below 20 a sideways market.", "A rising ADX can belong to a fall.")
        term("Supertrend", "ATR trail", "A line set a few ATRs from the price that flips sides when the trend turns.", "Price above the line is an uptrend, below it a downtrend.", "In a sideways market it flips again and again.")
        term("Stochastic", "%K, %D", "Where the close sits within the recent high-low range, from 0 to 100.", "Above 80 is near the top of the range, below 20 near the bottom.", "It stays at the extremes in a strong trend.", "(Close − Lowest low) / (Highest high − Lowest low) × 100")
        term("Commodity Channel Index", "CCI", "How far the price is from its usual level, measured against its usual swing.", "Beyond +100 or −100 is stretched.")
        term("Volume-weighted average price", "VWAP", "The average price paid today, weighted by volume. Large buyers use it to judge their own fills.", "Above it, today's buyers are in profit on average.", "It starts again each day and says little about longer periods.", "Sum(Price × Volume) / Sum(Volume)")
        term("Money Flow Index", "MFI", "Like the RSI, but it counts volume too.", "Above 80 is stretched upwards, below 20 downwards.")
        term("On-balance volume", "OBV", "A running total that adds the volume of rising days and takes away that of falling days.", "Rising while the price is flat hints at quiet buying.")
        term("Donchian channel", "n-day high and low", "The highest high and lowest low of the last n days.", "A close above the top is a classic trend-following buy.")
        term("Keltner channel", "EMA ± ATR", "A band around an EMA, set by the ATR.", "Bollinger Bands inside it mark a squeeze.")
        term("Ichimoku cloud", "trend in one view", "A set of lines that shows trend, momentum and support together. The shaded cloud is the support or resistance zone.", "Price above the cloud leans bullish, below it bearish.")
        term("Pivot points", "day's levels", "Support and resistance worked out from the previous day's high, low and close.", "Used mostly by day traders.", formula = "Pivot = (High + Low + Close) / 3")
        term("Relative strength", "against the index", "How a share has done compared with the Nifty over the same time.", "Shares that lead the index over 6 to 12 months have tended to go on leading.", "Different from the RSI.")
        term("Divergence", "price and indicator disagree", "The price makes a new high but the indicator does not, or the reverse.", "A warning that a move is tiring.", "It can last for weeks before anything happens.")
    }

    private val STATEMENTS = group("Company accounts") {
        term("Revenue", "sales, top line", "What a company earned from selling its goods and services, before any costs.", "Growth from selling more is healthier than growth from price rises alone.")
        term("EBITDA", "operating profit", "Profit before interest, tax, depreciation and amortisation. It shows what the business earns from its operations.", "Useful for comparing companies with different loans and tax.", "It leaves out the cost of replacing machines, which is real money.", "Revenue − Operating costs")
        term("EBIT", "profit before interest and tax", "EBITDA after taking off depreciation and amortisation, so it counts the wear on machines and buildings.", "Used in ROCE and interest coverage.", formula = "EBIT = EBITDA − Depreciation − Amortisation")
        term("Profit before tax", "PBT", "EBIT with other income added and interest taken off.", formula = "PBT = EBIT + Other income − Interest")
        term("Net profit", "PAT, bottom line", "What is left for shareholders after every cost and tax.", "Check that it is backed by operating cash flow.", "One-off gains, such as selling land, can inflate a year.", "PAT = PBT − Tax")
        term("Other income", "not from the business", "Income from outside the main business, such as interest on deposits.", "A profit made mostly of other income says little about the business.")
        term("Exceptional items", "one-offs", "Unusual gains or losses shown separately, such as a factory sale or a legal penalty.", "Leave them out when comparing years. Be wary of a company that has them every year.")
        term("Depreciation and amortisation", "D&A", "Spreading the cost of a machine, or of something like a patent, over the years it is used. No cash leaves in that year.")
        term("Balance sheet", "what it owns and owes", "A snapshot of what a company owns, what it owes and what belongs to shareholders on one day.", formula = "Assets = Liabilities + Equity")
        term("Reserves", "kept profits", "Profits kept in the business over the years instead of being paid out.", caveat = "They are not a pile of cash: most is already spent on assets.")
        term("Working capital", "day-to-day money", "Money tied up in stock and unpaid bills, less what is owed to suppliers.", "If it grows much faster than sales, cash is getting stuck.", formula = "Current assets − Current liabilities")
        term("Receivables", "debtors", "Money customers owe for goods already delivered.", "Rising faster than sales can mean customers are struggling or sales are being pushed.")
        term("Capital expenditure", "capex", "Money spent on factories, machines and other long-term assets.", "Heavy spending lowers cash now and may bring growth in 2 or 3 years.")
        term("Net debt", "loans less cash", "Total borrowing minus cash and liquid investments.", "Below zero means the company has more cash than loans.", formula = "Net debt = Borrowings − Cash")
        term("Contingent liabilities", "might have to pay", "Possible costs, such as court cases or guarantees, shown in the notes and not in the accounts.", "Compare them with the company's net worth.")
        term("Consolidated and standalone", "group or parent", "Consolidated results include subsidiaries. Standalone results are the parent company alone.", "Use consolidated figures for a group.")
        term("Order book", "work in hand", "Orders won but not yet delivered.", "Divide by yearly sales to see how many years of work it holds.", "Being the lowest bidder (L1) is not yet an order.")
        term("Guidance", "the company's forecast", "What management expects for sales, margins or profit.", "Check whether earlier guidance was met.")
        term("Concall", "earnings call", "The call after results in which management answers analysts' questions.", "Listen for what they avoid and what changed since last time.")
        term("Auditor's report", "the check", "The auditor's opinion on whether the accounts can be trusted.", "A qualified opinion, or an auditor who resigns midway, is a serious warning.")
        term("TTM", "trailing twelve months", "The last four quarters added together, for a fuller and fresher picture than the last financial year.")
    }

    private val BANKS = group("Banks and lenders") {
        term("Net interest income", "NII", "What a bank earns on loans less what it pays on deposits. It is a bank's version of sales.", formula = "Interest earned − Interest paid")
        term("Net interest margin", "NIM", "Net interest income as a percentage of the money lent and invested.", "Around 3 to 4% is common for Indian banks.", "A very high margin often means riskier loans.", "NII / Average earning assets × 100")
        term("Bad loans", "GNPA and NNPA", "Loans not repaid for over 90 days. Gross counts them all, net leaves out what the bank has already set aside for losses.", "Lower is better, and the direction matters as much as the level.")
        term("Provision coverage", "PCR", "How much of its bad loans a bank has already set money aside for.", "Above 70% is comfortable.", formula = "Provisions / Gross bad loans × 100")
        term("CASA ratio", "cheap deposits", "The share of deposits in current and savings accounts, on which a bank pays little interest.", "Higher means cheaper money to lend.")
        term("Capital adequacy", "CAR, CRAR", "A bank's own capital against its loans, weighted by risk. It is the cushion against losses.", "It must stay above the Reserve Bank's minimum. A bank close to it may have to raise money.")
        term("Credit-deposit ratio", "CD ratio", "How much of its deposits a bank has lent out.", "Very high leaves little room to grow without new deposits.")
        term("Assets under management", "AUM", "The total loans of a finance company, or the total money a fund looks after.")
    }

    private val OWNERS = group("Owners and conduct") {
        term("Promoter", "the controlling owners", "The founders or group in control of a company.", "A steady or rising stake is a good sign. Find out why if it keeps falling.")
        term("Pledged shares", "shares as security", "Promoter shares given to lenders as security for a loan.", "A high or rising share is a risk.", "If the price falls the lender can sell them, which pushes the price lower still.")
        term("FII and DII", "big institutions", "Foreign institutional investors (also FPI) are overseas funds. Domestic institutions are Indian mutual funds, insurers and pension funds.", "Their net buying and selling is published each day.", "One day means little, look at weeks.")
        term("Shareholding pattern", "who owns it", "A quarterly filing of how much is held by promoters, institutions and the public.")
        term("Insider trading", "legal and illegal", "Insiders may trade if they disclose it and avoid closed periods. Trading on information the public does not have is a crime.", "Promoters buying in the open market with their own money is worth noticing.")
        term("Related-party transactions", "deals with insiders", "Business between a company and firms owned by its promoters or their family.", "Large or growing amounts can be a way to move money out.")
        term("Open offer", "takeover offer", "An offer to buy shares from the public, required when someone crosses 25% or takes control.")
        term("Corporate governance", "how it is run", "Whether a company is run fairly for all its owners.", "Look at the auditors, independent directors, related-party deals and how small shareholders are treated.")
        term("Surveillance lists", "ASM and GSM", "Lists of shares the exchanges watch for unusual moves. They carry higher margins and tighter limits.", caveat = "They can be hard to sell.")
    }

    private val ACTIONS = group("Corporate actions") {
        term("Dividend", "cash paid out", "Part of the profit paid to shareholders in cash.", "The price usually drops by about the dividend on the ex-date.", "A very high yield can mean the market expects it to be cut.")
        term("Ex-date and record date", "who qualifies", "Shareholders on the company's list on the record date get the benefit. Buy before the ex-date to qualify.")
        term("Bonus issue", "free shares", "Extra shares given free in proportion to what you hold. In a 1:1 bonus you own twice as many at about half the price.", caveat = "Your total value does not change.")
        term("Stock split", "smaller pieces", "Each share is divided into several with a lower face value, and the price falls to match.", caveat = "It makes a share look cheaper, not better value.")
        term("Buyback", "company buys its shares", "A company buys back its own shares, which leaves fewer of them and raises earnings per share.", "Good when shares are cheap and the cash is spare.")
        term("Rights issue", "offer to holders", "New shares offered to existing shareholders, usually below the market price.", "Find out what the money is for. If you do nothing, your share of the company shrinks.")
        term("Preferential issue and QIP", "new shares to a few", "Shares sold to chosen investors, or to institutions in a QIP, to raise money quickly.", "It dilutes other owners, so look at the price and who is buying.")
        term("Dilution", "a smaller slice", "Your share of the company shrinks when new shares are issued.")
        term("Merger and demerger", "joining and splitting", "In a merger two companies become one. In a demerger a business is split into its own company, and holders get shares in both.")
        term("Delisting", "leaving the exchange", "A company's shares stop trading on the exchange, by choice or as a penalty.", caveat = "After a forced delisting shares can be close to impossible to sell.")
    }

    private val IPO = group("IPOs") {
        term("IPO", "initial public offering", "A company's first sale of shares to the public.", "Read what the money is for and how the price compares with listed rivals.")
        term("Fresh issue and offer for sale", "where the money goes", "In a fresh issue the money goes to the company. In an offer for sale (OFS) it goes to existing owners who are selling.")
        term("DRHP and RHP", "the prospectus", "The draft and final documents describing the business, its accounts and its risks.", "Start with the risk factors and the use of the money.")
        term("Price band and lot size", "how to bid", "The range within which you may bid, and the smallest number of shares you can apply for.")
        term("Subscription", "demand", "How many times the shares on offer were applied for. Reported separately for institutions (QIB), wealthy bidders (NII) and small investors (RII).", "Strong bidding by institutions says more than strong bidding by the public.")
        term("Grey market premium", "GMP", "An unofficial price for IPO shares before they list.", caveat = "Unregulated, thinly traded and easy to manipulate. It can vanish overnight.")
        term("Anchor investors", "early institutions", "Large institutions given shares a day before the issue opens.", "Watch the dates their lock-in ends, when they may sell.")
        term("ASBA", "blocked, not paid", "The application money stays in your bank account, blocked, until shares are allotted.")
        term("Lock-in", "cannot sell yet", "A period in which promoters, anchors or early investors may not sell.", "The price can come under pressure when it ends.")
    }

    private val DERIVATIVES = group("Futures and options") {
        term("Derivative", "F&O", "A contract whose value comes from something else, such as a share or an index.", caveat = "SEBI's studies found that about nine in ten individual F&O traders lose money.")
        term("Futures", "agree now, settle later", "A contract to buy or sell at a set price on a set date. You put up a margin, not the full value.", caveat = "Losses can be larger than the margin.")
        term("Call option", "marked CE", "The right, but not the duty, to buy at a set price. The buyer gains if the price rises enough.", "The most a buyer can lose is the premium.", "A seller's loss has no limit.")
        term("Put option", "marked PE", "The right, but not the duty, to sell at a set price. It gains when the price falls.", "Can be used as insurance on shares you own.", "This PE is not the P/E ratio.")
        term("Strike price", "the set price", "The price at which an option lets you buy or sell.")
        term("Premium", "cost of an option", "What the buyer pays the seller. It is made of intrinsic value plus time value.", formula = "Premium = Intrinsic value + Time value")
        term("Expiry", "last day", "The day a contract ends. Options with no intrinsic value then are worth nothing.", caveat = "Prices can swing wildly in the last hours. Stock contracts are settled in shares, which needs the full money.")
        term("Lot size", "smallest contract", "The number of shares in one contract. You trade in whole lots.")
        term("In, at and out of the money", "ITM, ATM, OTM", "In the money means the option would pay something if used now, at the money that the strike is about the current price, and out of the money that it would pay nothing.", caveat = "Cheap out-of-the-money options usually expire worthless.")
        term("Open interest", "OI", "Contracts still open at the end of the day.", "Price and OI both up is fresh buying. Price up and OI down is short sellers closing.", "Each contract has a buyer and a seller, so OI alone does not show a direction.")
        term("Put-call ratio", "PCR", "Open puts against open calls.", "Very high or very low readings are often read as a sign the crowd has gone too far.", formula = "Put open interest / Call open interest")
        term("Implied volatility", "IV", "The swing the option's price assumes for the future.", "Options are dear when IV is high. It often collapses right after results.")
        term("Option Greeks", "Δ Γ Θ V", "How an option's price reacts. Delta: to the share price. Gamma: how fast delta changes. Theta: value lost each day. Vega: to volatility.", "Time works against buyers and for sellers.")
        term("Max pain", "sellers' best price", "The price at which option buyers as a group would lose the most at expiry.", caveat = "A popular idea with weak evidence.")
        term("Rollover", "carry to next month", "Closing a contract near expiry and opening the same one in the next month.")
        term("F&O ban", "95% limit", "When open contracts pass 95% of the market-wide limit, only trades that reduce positions are allowed.")
        term("Hedging", "insurance", "Taking a position that gains when another loses.", "It costs money, and limits gains as well as losses.")
        term("Option spread", "buy one, sell another", "Buying and selling options on the same share together, to limit both cost and risk.", "The largest loss is known before you start.")
        term("Contango and backwardation", "futures above or below", "Contango is a futures price above today's price, the normal state. Backwardation is one below it.")
    }

    private val FUNDS = group("Funds and investing") {
        term("Mutual fund", "pooled money", "Money from many people invested together by a manager.")
        term("Net asset value", "NAV", "The value of one unit of a fund.", caveat = "A low NAV is not cheaper: only the percentage change matters.", formula = "(Assets − Liabilities) / Units")
        term("Index fund and ETF", "own the index", "Funds that copy an index at a low cost. An ETF is traded on the exchange like a share.", "Compare cost and how closely it follows the index.", "An ETF can trade away from its real value when few people trade it.")
        term("Expense ratio", "yearly fee", "The fund's yearly charge, taken out of its value.", "1% a year takes away nearly a fifth of the final amount over 20 years.")
        term("Direct and regular plans", "with or without commission", "The same fund, but a regular plan pays a commission to the seller each year and a direct plan does not.")
        term("SIP", "systematic investment plan", "Putting in a fixed amount at regular times, so you buy more units when prices are low.", caveat = "It builds a habit and spreads your entry. It does not prevent losses.")
        term("XIRR", "your real return", "The yearly return when money went in and out on different dates.", "Use it, not the simple gain, to judge a SIP or a portfolio.")
        term("Alpha", "beating the market", "The return above what the market and the risk taken would explain.")
        term("Sharpe ratio", "return for the risk", "Return above a safe deposit, for each unit of volatility.", "Above 1 is good. Compare only over the same period.", formula = "(Return − Risk-free return) / Standard deviation")
        term("Tracking error", "how closely it follows", "How far an index fund's returns stray from its index.", "Lower is better.")
        term("Exit load", "fee for leaving early", "A charge for selling a fund within a set time.")
        term("Diversification", "not all in one place", "Holding different kinds of investment so one failure does not sink you.", "Fifteen to twenty shares in different industries remove most single-company risk.", "In a crash most shares fall together.")
        term("Asset allocation", "the mix", "How you divide money between shares, bonds, gold and cash.", "Money you need within 3 to 5 years should not be in shares.")
        term("Rebalancing", "back to the plan", "Selling some of what has grown and buying what has lagged, to return to your chosen mix.")
        term("Compounding", "gains on gains", "Earning returns on past returns.", "Divide 72 by the yearly return to see roughly how many years it takes to double.", formula = "Final = Start × (1 + r)^years")
        term("Value and growth investing", "two styles", "Value investors look for shares priced below what the business is worth. Growth investors pay more for fast-growing companies.", caveat = "A share that is cheap for good reason is called a value trap.")
    }

    private val COSTS = group("Charges and tax") {
        term("Brokerage", "the broker's fee", "What the broker charges per trade. Many charge nothing for delivery and a flat fee for the rest.")
        term("STT", "securities transaction tax", "A tax on every trade in shares and F&O, collected through the broker. You pay it even when you lose.", "It is usually the largest charge on a delivery trade.")
        term("Other trading charges", "stamp duty, GST, DP", "Exchange and SEBI fees, stamp duty on buying, GST on the fees, and a depositary (DP) charge when you sell from your demat account.", "Tap a paper trade to see each one worked out.")
        term("Short-term capital gain", "STCG", "Profit on listed shares sold within 12 months. It is taxed at a higher rate than long-term gains.", caveat = "Rates change with the Budget. Check the current one before you act.")
        term("Long-term capital gain", "LTCG", "Profit on listed shares held for more than 12 months. Gains up to a yearly limit are free of tax.", caveat = "Rates and the limit change with the Budget. Check the current ones before you act.")
        term("Tax-loss harvesting", "using losses", "Selling a losing holding to set the loss against gains.", "Short-term losses can be set against any capital gain, long-term losses only against long-term gains.")
        term("Income from F&O and intraday", "business income", "Profits from F&O and day trading are taxed as business income at your own rate, not as capital gains.", caveat = "The rules for losses and audits are detailed, so ask an accountant.")
    }

    private val ECONOMY = group("The economy") {
        term("Repo rate", "RBI's lending rate", "The rate at which the Reserve Bank lends to banks. It steers all other interest rates.", "Cuts tend to help banks, property and cars. Rises do the opposite.")
        term("Inflation", "CPI and WPI", "How fast prices rise. CPI measures what households pay, WPI wholesale prices.", "High inflation makes rate rises more likely.")
        term("GDP", "size of the economy", "The value of everything the country produces.", caveat = "The stock market looks ahead and often moves before the figures.")
        term("Bond yield", "10-year G-sec", "What government bonds pay. It is the safe return that shares have to beat.", "When yields rise, high-priced growth shares suffer most.", "Bond prices fall when yields rise.")
        term("Rupee and dollar", "USD/INR", "How many rupees a dollar costs.", "A weaker rupee helps exporters such as IT and medicines, and hurts importers of oil.")
        term("Crude oil", "Brent", "India imports most of its oil, so a rise feeds inflation and weakens the rupee.", "Bad for paints, tyres and airlines, good for oil producers.")
        term("PMI", "purchasing managers' index", "A monthly survey of companies.", "Above 50 means growth, below 50 shrinking.")
        term("Fiscal deficit", "government borrowing", "How much more the government spends than it earns, as a share of GDP.")
        term("US Federal Reserve", "the Fed", "America's central bank. Its rates move money in and out of markets such as India.")
        term("Gift Nifty", "early signal", "Nifty futures traded in Gujarat's GIFT City for most of the day and night.", "It hints at how the Nifty will open.")
        term("Monsoon", "rain and demand", "Good rain supports farm incomes and rural spending, and keeps food prices down.")
    }

    val ALL: List<Term> = listOf(BASICS, ORDERS, CHARTS, INDICATORS, STATEMENTS, BANKS, OWNERS, ACTIONS, IPO, DERIVATIVES, FUNDS, COSTS, ECONOMY).flatten()
}
