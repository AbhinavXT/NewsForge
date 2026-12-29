package com.abhinavxt.newsforge.core.notify

/**
 * Whether a headline reports something that has happened to a company: a cyber attack or data breach, a
 * service outage, a fire, a blast, an accident or a plant shut down. No kind of story covers these, so
 * the alert policy asks here. It reads words only; which company the headline names is the caller's to say.
 */
object IncidentHeadline {

    fun matches(title: String): Boolean {
        if (NOT_NEWS_OF_ONE.containsMatchIn(title)) return false
        val said = title.replace(DENIED, " ").replace(FIGURE_OF_SPEECH, " ")
        return HARM.containsMatchIn(said) || (STOPPAGE.containsMatchIn(said) && !PLANNED.containsMatchIn(said))
    }

    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private const val WORKS = "(?:plant|unit|factory|facility|refinery|smelter|mill|mine)s?"

    /** What burns when it is "on fire"; anything else on fire is doing well. */
    private const val THING = "(?:$WORKS|warehouses?|godowns?|depots?|buildings?|offices?|stores?|showrooms?|trucks?|bus(?:es)?|cars?|scooters?|trains?|ships?|vessels?|tankers?|rigs?)"

    private const val CYBER = "(?:cyber[\\s-]?(?:security )?(?:attack|incident|breach|fraud|heist|event)s?|ransomware|hacked|hack(?:ing)?|hackers?|" +
        "data (?:breach|leak|theft)(?:es|s)?|security breach(?:es)?)"

    private val HARM = regex(
        listOf(
            "cyber[\\s-]?(?:security )?(?:attack|incident|breach|fraud|heist|event)s?",
            "ransomware", "hacked", "hackers?", "data (?:breach|leak|theft)", "security breach",
            "fire (?:breaks out|broke out|erupts|guts|engulfs|at|in)", "(?:catches|caught) fire", "(?:major|massive) fire", "blaze",
            "$THING (?:is )?on fire",
            "explosion", "blast (?:at|in|rocks|hits|kills)", "boiler blast",
            "accident (?:at|in|kills)", "(?:fatal|industrial) accident", "gas leak",
            "mine (?:accident|collapse|disaster|mishap|rescue)", "(?:roof|wall) collapse",
        ).joinToString("|", "\\b(?:", ")\\b"),
    )

    /** What a company can also do on purpose, by plan. */
    private val STOPPAGE = regex(
        listOf(
            "outages?", "technical glitch",
            "(?:banking|digital|online|mobile|upi|app) services? (?:\\w+ )?(?:suspended|hit|disrupted|down)",
            "$WORKS (?:shut(?: ?down)?|closed|sealed|halted|suspended|shutdown)",
            "(?:shuts?|shut down|halts?|suspends?) (?:[\\w'’-]+ ){0,4}?(?:$WORKS|production|operations)",
            "shutdown (?:at|of)", "production (?:halted|suspended|stopped|disrupted)",
        ).joinToString("|", "\\b(?:", ")\\b"),
    )

    private val PLANNED = regex(
        "(?<!\\b(?:after|following|despite|beyond) (?:a )?)\\b(?:scheduled|planned|routine|annual|periodic|regular)\\s+(?:\\w+\\s+){0,2}?(?:maintenance|shut ?down|turnaround|upgrades?|outages?|overhaul|downtime)\\b|" +
            "\\bfor (?:(?!(?:unplanned|unscheduled|emergency|urgent)\\b)[\\w-]+ ){0,2}?(?:maintenance|upgrades?|relining|overhaul)\\b|" +
            "(?<!unplanned |unscheduled |emergency |urgent )\\bmaintenance (?:shut ?down|turnaround|window|activity|work|break)\\b",
    )

    private const val PRICED = "(?:shares?|stocks?|scrips?|counters?|rally|bulls|markets?|sales|investors)"

    /** "Tata Steel's blast furnace" is a machine; what is said to blow up or burn beside it still counts. */
    private val FIGURE_OF_SPEECH = regex(
        "\\bfire sale\\b|\\bunder fire\\b|\\bcease-?fire\\b|" +
            "\\b$PRICED (?:\\w+ )?(?:(?:is|are) )?(?:on|catch(?:es)?|caught) fire\\b|(?<!\\b$THING (?:is )?)\\bon fire\\b|" +
            "\\b$PRICED blaze\\b|\\btrail[\\s-]blaze\\b|\\bblaze (?:a |new )*trails?\\b|" +
            "\\bexplosion (?:in|of) (?:\\w+ )?(?:demand|sales|orders?|growth|interest|volumes?|traffic)\\b|" +
            "\\b(?:(?:shuts?|shut ?down|halts?|suspends?|closes?)(?: down)?\\s+(?:of\\s+)?(?:[\\w'’.-]+\\s+){0,3}?)?blast furnaces?(?:\\s+(?:no\\.?\\s*)?\\d+)?(?:\\s+(?:at|in)\\s+(?:[\\w'’-]+\\s+){0,3}?$WORKS)?\\b",
    )

    /** Only what is itself denied: "denies role in blast" and "denies delay after data breach" tell of one. */
    private val DENIED = regex(
        "\\b(?:den(?:y|ies|ied|ying)|refut(?:es?|ed)|rubbish(?:es|ed)|dismiss(?:es|ed)|rejects?|rules? out|no)\\s+" +
            "(?:(?:any|an?|the|its|of|being|was|were|been|it|that|suffering|facing|reports?|claims?|rumou?rs?|allegations?|talk|media|social|alleged|" +
            "customer|user|client|major|massive|fresh|new|evidence|signs?)\\s+){0,5}$CYBER\\b(?:\\s+(?:reports?|claims?|rumou?rs?|allegations?))?|" +
            "\\b$CYBER (?:reports?|claims?|rumou?rs?|allegations?) (?:(?:are|is|as) )?(?:false|fake|baseless|untrue|unfounded|denied)\\b",
    )

    /** A list of stocks, or something a company sells or signs up to against the harm. */
    private val NOT_NEWS_OF_ONE = regex(
        "\\bstocks (?:to|in|that)\\b|\\b(?:these|other) (?:\\w+ )?(?:stocks|shares)\\b|\\b\\d+ (?:\\w+ )?(?:stocks|companies)\\b|" +
            "\\b(?:launch\\w*|unveil\\w*|introduc\\w+|rolls? out)\\b|\\binsurance (?:cover|policy|product|plan)\\b|\\bsafety (?:product|solution|system)s?\\b|" +
            "\\b(?:partner(?:s|ed|ship)?|t(?:ies|ied) up|tie-?up|teams? up|joins? hands|collaborat\\w+|mou|pact|alliance)\\b.*" +
            "\\b(?:to (?:help )?(?:\\w+ )?(?:stop|fight|prevent|combat|detect|tackle|counter|thwart|curb)|against|protection from)\\b.*\\b$CYBER\\b",
    )
}
