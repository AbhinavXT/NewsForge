package com.abhinavxt.newsforge.core.research

/** How much one pass over the holdings may ask NSE: so many stocks, and no more once it stops answering. */
class ReadBudget(private var stocks: Int, private val maxFailures: Int = 2) {
    private var failures = 0
    var used = 0
        private set

    val open: Boolean get() = stocks > 0 && failures < maxFailures

    fun spent(answered: Boolean) {
        stocks--
        used++
        failures = if (answered) 0 else failures + 1
    }
}
