package com.abhinavxt.newsforge.core.plan

/** Undoes a delete: [item] goes back at [index], unless one like it is already there. */
fun <T> List<T>.putBack(index: Int, item: T, same: (T) -> Boolean): List<T> =
    if (any(same)) this else toMutableList().apply { add(index.coerceIn(0, size), item) }
