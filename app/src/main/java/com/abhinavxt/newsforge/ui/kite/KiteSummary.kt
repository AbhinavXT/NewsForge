package com.abhinavxt.newsforge.ui.kite

import com.abhinavxt.newsforge.core.desk.DeskPayload
import com.abhinavxt.newsforge.core.home.AccountSummary
import com.abhinavxt.newsforge.core.home.HomePrice
import com.abhinavxt.newsforge.data.KiteAccount

/** The quotes newer than the account read, taken and judged fresh as Home does. */
internal fun kitePrices(account: KiteAccount, quotes: Map<String, DeskPayload>, nowMillis: Long = System.currentTimeMillis()): Map<String, HomePrice> =
    AccountSummary.newer(quotes, account.atMillis) { AccountSummary.price(it, nowMillis) }

/** The Zerodha screen's totals: the same sums as the Home account card. */
internal fun kiteSummary(account: KiteAccount, prices: Map<String, HomePrice>, nowMillis: Long = System.currentTimeMillis()): AccountSummary =
    AccountSummary.zerodha(account.holdings, account.positions + account.closed, account.free, prices, account.atMillis, nowMillis)
