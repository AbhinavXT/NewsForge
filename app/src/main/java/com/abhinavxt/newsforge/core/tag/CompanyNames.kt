package com.abhinavxt.newsforge.core.tag

/** Additions to the phrase table that come from how company names relate to each other. */
internal object CompanyNames {

    /** A company's name as tokens, without the legal suffix it ends in. */
    class Name(val symbol: String, val tokens: List<String>) {
        /** "vedanta", "vedanta aluminium": every start of the name short of the whole, the shortest first. */
        val starts: Array<String> = run {
            val built = StringBuilder()
            Array(tokens.size - 1) { i ->
                if (i > 0) built.append(' ')
                built.append(tokens[i]).toString()
            }
        }
    }

    /**
     * The starts of longer names that stand for the longer name. Where a company's name opens with another
     * company's phrase ("Vedanta Aluminium Metal", "LIC Housing Finance"), every longer start of it is its
     * own, or a headline that shortens it is read as the other company. The same goes for the names of
     * companies whose first word or ticker is an ordinary one, which the word alone cannot reach. A start
     * that two companies share is neither's.
     *
     * [word] says that a single token is an ordinary word.
     */
    fun starts(names: List<Name>, table: Map<String, String>, word: (String) -> Boolean): Map<String, String> {
        // Which Tata Motors is meant is settled from the whole text, not by the word that follows.
        val shared = TataMotors.SHARED_NAMES.map { SymbolLexicon.tokenize(it).joinToString(" ") }.toSet()
        val wanted = HashSet<String>()
        for (name in names) {
            val starts = name.starts
            val parent = starts.indexOfFirst { start -> table[start].let { it != null && it != name.symbol } }
            val from = when {
                parent >= 0 && starts[parent] !in shared -> parent + 1
                word(name.tokens.first()) || word(name.symbol.lowercase()) -> 1
                else -> continue
            }
            for (i in from until starts.size) wanted += starts[i]
        }
        val claimed = HashMap<String, String?>()
        for (name in names) {
            for (start in name.starts) {
                if (start !in wanted) continue
                claimed[start] = if (start in claimed && claimed[start] != name.symbol) null else name.symbol
            }
        }
        val owned = HashMap<String, String>()
        for ((start, symbol) in claimed) {
            if (symbol != null && start !in table && !start.endsWith("~corp")) owned[start] = symbol
        }
        return owned
    }

    /**
     * Names as headlines shorten them, "Alembic Pharma" for Alembic Pharmaceuticals. One that another company
     * owns, or that two companies come to, is left out.
     */
    fun shortened(names: List<Name>, table: Map<String, String>): Map<String, String> = names
        .filter { name -> name.tokens.size > 1 && name.tokens.any { it in SHORT_FORMS } }
        .groupBy({ name -> name.tokens.joinToString(" ") { SHORT_FORMS[it] ?: it } }, { it.symbol })
        .filter { (short, symbols) -> short !in table && symbols.distinct().size == 1 }
        .mapValues { it.value.first() }

    private val SHORT_FORMS = mapOf(
        "pharmaceuticals" to "pharma", "pharmaceutical" to "pharma", "laboratories" to "labs",
        "infrastructure" to "infra", "infrastructures" to "infra", "infraprojects" to "infra",
        "technologies" to "tech", "technology" to "tech", "chemicals" to "chem", "engineering" to "engg",
        "international" to "intl",
    )

    /**
     * Phrases that would match a listed company and are not it: unlisted arms and namesakes of a listed
     * name, and the central bank, whose name reads as Bank of India's once "of" is dropped.
     */
    val NOBODYS = listOf(
        "SBI Securities", "SBI Capital", "SBI Caps", "SBI Mutual Fund", "SBI MF", "SBI Research",
        "SBI General", "SBI Holdings", "LIC Mutual Fund", "LIC MF", "Reserve Bank of India",
        "Raymond James", "Schneider National",
    )
}
