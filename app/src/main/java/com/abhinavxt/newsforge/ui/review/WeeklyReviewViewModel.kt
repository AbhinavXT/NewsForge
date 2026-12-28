package com.abhinavxt.newsforge.ui.review

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.core.summary.WeeklyReview
import com.abhinavxt.newsforge.data.WeeklyReviewRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class WeeklyReviewState(val review: WeeklyReview? = null, val loading: Boolean = true, val failed: Boolean = false)

class WeeklyReviewViewModel(
    private val repository: WeeklyReviewRepository,
    private val clock: () -> Long = System::currentTimeMillis,
) : ViewModel() {
    private val mutable = MutableStateFlow(WeeklyReviewState())
    val state: StateFlow<WeeklyReviewState> = mutable.asStateFlow()
    private var busy = false

    /** Shows the saved review; one is built only when there is none for the latest finished week. */
    fun load() = run(force = false)

    fun refresh() = run(force = true)

    private fun run(force: Boolean) {
        if (busy) return
        busy = true
        viewModelScope.launch {
            try {
                val saved = repository.saved()
                if (saved != null) mutable.value = mutable.value.copy(review = saved)
                if (force || WeeklyReview.outdated(saved, clock())) {
                    mutable.value = mutable.value.copy(loading = true)
                    mutable.value = WeeklyReviewState(repository.refresh(), loading = false)
                } else {
                    mutable.value = mutable.value.copy(loading = false)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutable.value = mutable.value.copy(loading = false, failed = true)
            } finally {
                busy = false
            }
        }
    }

    companion object {
        fun factory(repository: WeeklyReviewRepository): ViewModelProvider.Factory =
            viewModelFactory { initializer { WeeklyReviewViewModel(repository) } }
    }
}
