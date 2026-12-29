package com.abhinavxt.newsforge.core.notify

/**
 * Whether a headline reports something that has happened to a company: a cyber attack or data breach, a
 * service outage, a fire, a blast, an accident or a plant shut down. No kind of story covers these, so
 * the alert policy asks here. It reads words only; which company the headline names is the caller's to say.
 */
object IncidentHeadline {

    fun matches(title: String): Boolean =
        !NOT_NEWS_OF_ONE.containsMatchIn(title) && INCIDENT.containsMatchIn(title.replace(FIGURE_OF_SPEECH, " "))

    private fun regex(pattern: String) = Regex(pattern, RegexOption.IGNORE_CASE)

    private const val WORKS = "(?:plant|unit|factory|facility|refinery|smelter|mill|mine)s?"

    private val INCIDENT = regex(
        listOf(
            "cyber[\\s-]?(?:security )?(?:attack|incident|breach|fraud|heist|event)s?",
            "ransomware", "hacked", "hackers?", "data (?:breach|leak|theft)", "security breach",
            "outages?", "technical glitch",
            "(?:banking|digital|online|mobile|upi|app) services? (?:\\w+ )?(?:suspended|hit|disrupted|down)",
            "fire (?:breaks out|broke out|erupts|guts|engulfs|at|in)", "(?:catches|caught) fire", "(?:major|massive) fire", "blaze",
            "explosion", "blast (?:at|in|rocks|hits|kills)", "boiler blast",
            "accident (?:at|in|kills)", "(?:fatal|industrial) accident", "gas leak",
            "mine (?:accident|collapse|disaster|mishap|rescue)", "(?:roof|wall) collapse",
            "$WORKS (?:shut(?: ?down)?|closed|sealed|halted|suspended|shutdown)",
            "(?:shuts?|shut down|halts?|suspends?) (?:[\\w'’-]+ ){0,4}?(?:$WORKS|production|operations)",
            "shutdown (?:at|of)", "production (?:halted|suspended|stopped|disrupted)",
        ).joinToString("|", "\\b(?:", ")\\b"),
    )

    private val FIGURE_OF_SPEECH = regex("\\bfire sale\\b|\\bunder fire\\b|\\bcease-?fire\\b")

    /** A list of stocks, or something a company is selling against the harm. */
    private val NOT_NEWS_OF_ONE = regex(
        "\\bstocks (?:to|in|that)\\b|\\b(?:these|other) (?:\\w+ )?(?:stocks|shares)\\b|\\b\\d+ (?:\\w+ )?(?:stocks|companies)\\b|" +
            "\\b(?:launch\\w*|unveil\\w*|introduc\\w+|rolls? out)\\b|\\binsurance (?:cover|policy|product|plan)\\b|\\bsafety (?:product|solution|system)s?\\b",
    )
}
