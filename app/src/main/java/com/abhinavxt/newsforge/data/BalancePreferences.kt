package com.abhinavxt.newsforge.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.abhinavxt.newsforge.core.portfolio.BalanceLimits
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch

/**
 * The most the reader wants in one stock, one sector and the three largest. It holds no secret,
 * so Auto Backup takes it with the other preferences.
 */
class BalancePreferences(
    open: () -> SharedPreferences,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(context: Context) : this({ context.applicationContext.getSharedPreferences("balance", Context.MODE_PRIVATE) })

    private val prefs by lazy(open)
    private val writes = CoroutineScope(SupervisorJob() + io)
    private val state = MutableStateFlow<BalanceLimits?>(null)

    /** The stored limits, read off the main thread on first collection, then every change. */
    val limits: Flow<BalanceLimits> = flow {
        // A save that came first wins over what was on disk.
        if (state.value == null) state.compareAndSet(null, decode(prefs.getString(KEY, null)))
        emitAll(state.filterNotNull())
    }.flowOn(io)

    /** Held to the allowed range, seen by [limits] at once and written off the caller's thread. */
    fun save(limits: BalanceLimits) {
        state.value = limits.clamped()
        writes.launch {
            // The newest, whichever save this write is for: two can run out of order.
            synchronized(writes) {
                state.value?.let { prefs.edit { putString(KEY, "${it.stock},${it.sector},${it.top3}") } }
            }
        }
    }

    /** As text, since a float would move a limit off the share the reader set. */
    private fun decode(stored: String?): BalanceLimits {
        val parts = stored?.split(',').orEmpty()
        val default = BalanceLimits()
        fun at(i: Int, or: Double) = parts.getOrNull(i)?.toDoubleOrNull() ?: or
        return BalanceLimits(at(0, default.stock), at(1, default.sector), at(2, default.top3)).clamped()
    }

    private companion object {
        const val KEY = "limits"
    }
}
