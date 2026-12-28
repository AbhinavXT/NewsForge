package com.abhinavxt.newsforge.data

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.abhinavxt.newsforge.core.home.HomeLayout
import com.abhinavxt.newsforge.core.home.HomeList
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch

/**
 * What the reader chose to see on the home page. It holds no secret, so Auto Backup takes it with
 * the other preferences.
 */
class HomePreferences(
    open: () -> SharedPreferences,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(context: Context) : this({ context.applicationContext.getSharedPreferences("home", Context.MODE_PRIVATE) })

    private val prefs by lazy(open)
    private val writes = CoroutineScope(SupervisorJob() + io)
    private val state = MutableStateFlow<HomeLayout?>(null)

    /**
     * The layout as it is now, null until [layout] has read it. It changes within [save], [update] and
     * [reset], so a screen showing this never has an older copy of its own to write back.
     */
    val current: StateFlow<HomeLayout?> = state.asStateFlow()

    /** The stored layout, read off the main thread on first collection, then every change. */
    val layout: Flow<HomeLayout> = flow {
        // A save that came first wins over what was on disk.
        if (state.value == null) state.compareAndSet(null, HomeLayout.decode(prefs.getString(KEY, null), LIST_IDS, HEADER_INDICES))
        emitAll(state.filterNotNull())
    }.flowOn(io)

    /** Seen by [layout] at once; the file is opened and written off the caller's thread. */
    fun save(layout: HomeLayout) {
        state.value = layout
        write()
    }

    /** [change] applied to the newest layout; nothing before it has been read. */
    fun update(change: (HomeLayout) -> HomeLayout) {
        if (state.updateAndGet { it?.let(change) } != null) write()
    }

    private fun write() {
        writes.launch {
            // The newest, whichever save this write is for: two can run out of order.
            synchronized(writes) { prefs.edit { putString(KEY, state.value?.encode()) } }
        }
    }

    fun reset() = save(HomeLayout.default(LIST_IDS))

    companion object {
        private const val KEY = "layout"
        val LIST_IDS = HomeList.entries.map { it.id }

        /** The indices the header can show, by NSE's own names. */
        val HEADER_INDICES = listOf(
            "NIFTY 50", "NIFTY BANK", "NIFTY NEXT 50", "NIFTY 100", "NIFTY 500", "NIFTY MIDCAP 100",
            "NIFTY SMALLCAP 100", "NIFTY IT", "NIFTY AUTO", "NIFTY PHARMA", "NIFTY FMCG", "NIFTY METAL", "INDIA VIX",
        )
    }
}
