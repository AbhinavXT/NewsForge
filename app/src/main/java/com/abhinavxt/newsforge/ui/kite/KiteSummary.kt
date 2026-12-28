package com.abhinavxt.newsforge.ui.kite

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.home.AccountSummary
import com.abhinavxt.newsforge.core.home.HomePrice
import com.abhinavxt.newsforge.core.kite.LoginPrompt
import com.abhinavxt.newsforge.data.KiteAccount

/** The quotes newer than the account read, as Home takes them. */
internal fun kitePrices(account: KiteAccount, quotes: Map<String, DeskPayload>): Map<String, HomePrice> =
    AccountSummary.newer(quotes, account.atMillis) { row -> row.ltp?.takeIf { it > 0 }?.let { HomePrice(it) } }

/** The Zerodha screen's totals: the same sums as the Home account card. */
internal fun kiteSummary(account: KiteAccount, prices: Map<String, HomePrice>, nowMillis: Long = System.currentTimeMillis()): AccountSummary =
    AccountSummary.zerodha(
        account.holdings, account.positions + account.closed, account.free, prices,
        LoginPrompt.loginDay(account.atMillis) == LoginPrompt.loginDay(nowMillis),
    )
