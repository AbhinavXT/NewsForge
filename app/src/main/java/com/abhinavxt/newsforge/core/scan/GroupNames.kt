package com.abhinavxt.newsforge.core.scan

import com.abhinavxt.newsforge.core.research.Fundamentals

/** The sectors and industries some company pages give, each as written there, with how many companies are in it. */
data class GroupNames(val sectors: Map<String, Int> = emptyMap(), val industries: Map<String, Int> = emptyMap()) {

    fun of(industry: Boolean): Map<String, Int> = if (industry) industries else sectors

    /** [name] as the pages write it, or with its first letter raised. */
    fun cased(industry: Boolean, name: String): String =
        of(industry).keys.firstOrNull { Formula.groupName(it) == name } ?: name.replaceFirstChar(Char::uppercase)

    /** Says which names in [query] no page has. Silent with no pages at all, where nothing is known either way. */
    fun note(query: Formula.Query?): String? = query?.members.orEmpty().flatMap { member ->
        val held = of(member.industry).keys
        if (held.isEmpty()) return@flatMap emptyList()
        val known = held.mapTo(HashSet(), Formula::groupName)
        member.names.filter { it !in known }.map { name ->
            val nearest = held.sortedWith(compareBy<String> { far(name, Formula.groupName(it)) }.thenBy { it }).take(NEAREST)
            "No company on this phone is in the ${member.word} “$name”. Nearest: ${nearest.joinToString("; ")}." +
                if (',' in name) " Separate two names with “;”." else ""
        } + listOfNotNull(hint(member, known))
    }.distinct().joinToString(" ").ifEmpty { null }

    /** For a sector name no page has: an industry's, or that of the wider groups the pages leave out. */
    private fun hint(member: Formula.Node.Member, sectors: Set<String>): String? {
        val unknown = member.names.filter { it !in sectors }
        if (member.industry || unknown.isEmpty()) return null
        val narrower = industries.keys.mapTo(HashSet(), Formula::groupName)
        return unknown.firstOrNull { it in narrower }?.let { "“$it” is an industry: write industry($it)." }
            ?: "A wider group, such as Financial Services, is not on the company pages: name its sectors, split by “;”."
    }

    /** Letters to change, after names that hold one another. */
    private fun far(a: String, b: String): Int {
        if (a in b || b in a) return 0
        var row = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val next = IntArray(b.length + 1) { i + 1 }
            for (j in b.indices) next[j + 1] = minOf(next[j] + 1, row[j + 1] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
            row = next
        }
        return row[b.length]
    }

    companion object {
        private const val NEAREST = 3

        fun of(pages: Collection<Fundamentals>): GroupNames {
            fun count(name: (Fundamentals) -> String?) = pages.mapNotNull { name(it)?.trim()?.ifEmpty { null } }
                .groupBy(Formula::groupName).values.associate { it.first() to it.size }.toSortedMap(String.CASE_INSENSITIVE_ORDER)
            return GroupNames(count { it.broadIndustry }, count { it.industry })
        }
    }
}
