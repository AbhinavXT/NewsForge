package com.abhinavxt.newsforge.core.tag

/** When a lone word that is also a ticker is only a word. */
internal object WordTickers {

    /** Ordinary words that are tickers or first words: a company only when written in capitals. */
    val CAPITALS_ONLY = setOf(
        "retail", "campus", "advance", "wealth", "priority", "celebrity", "speciality", "affordable",
        "landmark", "fusion", "reliable", "wheels", "prudent", "pyramid", "german",
    )

    /** "LTM EPS", "LTM revenue": the last twelve months, not the company. [start] to [end] is the "LTM". */
    fun isTwelveMonths(text: String, start: Int, end: Int): Boolean {
        if (METRIC_BEFORE.containsMatchIn(text.substring(maxOf(0, start - 20), start))) return true
        val after = text.substring(end, minOf(text.length, end + 40))
        // A headline that opens "LTM profit rises" is the company's own.
        return METRIC_AFTER.containsMatchIn(after) && !(start == 0 && MOVES.containsMatchIn(after))
    }

    /** "FY23 ITC claims", "GST ITC refund": the input tax credit, not the company. "ITC claims a lead" is the company. */
    fun isTaxCredit(text: String, start: Int, end: Int): Boolean {
        val before = text.substring(0, start)
        val after = text.substring(end)
        if (TAX_BEFORE.containsMatchIn(before)) return true
        return CREDIT_AFTER.containsMatchIn(after) && !(OPENS_CLAUSE.containsMatchIn(before) && PAYS.containsMatchIn(after))
    }

    private val CREDIT_AFTER = Regex(
        "^\\s+(?:credits?(?!\\s+ratings?\\b)|refunds?|reversals?|mismatch|(?:wrongly )?availed|" +
            "claims?(?=\\s*(?:$|[,.;:|)–—-])|\\s+(?:of|worth|under|by|denied|rejected|blocked)\\b))\\b",
        RegexOption.IGNORE_CASE,
    )

    /** "ITC refunds Rs 200 crore to customers": the company pays. Exporters and taxpayers get tax back. */
    private val PAYS = Regex(
        "^\\s+(?:refunds|credits)\\s+(?:(?:rs\\.?|inr|₹)\\s?[\\d,.]+[^,;:]{0,30}?\\s+to\\s+(?!(?:\\w+\\s+)?(?:exporters|taxpayers|assessees|firms|businesses|traders)\\b)|" +
            "(?:\\w+\\s+)?(?:customers|consumers|buyers|shoppers|guests|employees|staff|farmers|dealers|distributors|shareholders|investors)\\b)",
        RegexOption.IGNORE_CASE,
    )
    private val OPENS_CLAUSE = Regex("(?:^|[:;,|–—]|\\s-)\\s*$")
    private val TAX_BEFORE = Regex("\\b(?:GST|input tax(?: credit)?)\\s*\\(?$", RegexOption.IGNORE_CASE)

    private const val METRIC = "(?:EPS|P/E|PE|revenue|sales|EBITDA|EBIT|earnings|profit|margins?|basis|ROE|ROCE|" +
        "FCF|free cash flow|net (?:income|profit|sales)|dividend|yield)"

    private val METRIC_BEFORE = Regex("\\b$METRIC\\s*\\(\\s*$", RegexOption.IGNORE_CASE)
    private val METRIC_AFTER = Regex("^[ -]+$METRIC\\b", RegexOption.IGNORE_CASE)
    private val MOVES = Regex(
        "^[ -]+$METRIC\\s+(?:rises|falls|grows|jumps|declines|drops|surges|climbs|slips|up|down|beats|misses)\\b",
        RegexOption.IGNORE_CASE,
    )
}
