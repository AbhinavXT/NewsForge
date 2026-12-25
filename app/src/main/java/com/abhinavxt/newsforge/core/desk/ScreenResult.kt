package com.abhinavxt.newsforge.core.desk

/** A named list of symbols a scan picked out. Transient, unlike the watchlist: each run replaces it whole. */
data class ScreenResult(
    val name: String,
    val symbols: List<String>,
    val takenAtMillis: Long?,
)
