package com.abhinavxt.newsforge.ui.filing

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.abhinavxt.newsforge.data.FilingFiles
import com.abhinavxt.newsforge.data.PdfPages
import com.abhinavxt.newsforge.di.AppContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed interface FilingState {
    data object Loading : FilingState
    data class Ready(val file: File, val pages: Int) : FilingState
    data class Failed(val message: String) : FilingState
}

/** Gets one PDF onto the phone; the screen draws it. Kept by the link, so turning the phone does not download again. */
class FilingViewModel(
    private val files: FilingFiles,
    private val url: String,
) : ViewModel() {
    private val state = MutableStateFlow<FilingState>(FilingState.Loading)
    val uiState: StateFlow<FilingState> = state.asStateFlow()
    private var loading: Job? = null

    /** When the screen is shown, and again on Try again. */
    fun load(retry: Boolean = false) {
        if (loading?.isActive == true) return
        val now = state.value
        // The system may have emptied the cache since it was read.
        if (now is FilingState.Ready && now.file.isFile) return
        if (now is FilingState.Failed && !retry) return
        state.value = FilingState.Loading
        loading = viewModelScope.launch {
            state.value = try {
                when (val got = files.get(url)) {
                    is FilingFiles.Got.Failed -> FilingState.Failed(got.message)
                    is FilingFiles.Got.Ready -> opened(got.file)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                FilingState.Failed("The file could not be saved on this phone.")
            }
        }
    }

    private suspend fun opened(file: File): FilingState = withContext(Dispatchers.IO) {
        try {
            val pdf = PdfPages.open(file)
            val pages = pdf.sizes.size
            pdf.close(viewModelScope)
            if (pages == 0) FilingState.Failed("This PDF has no pages.") else FilingState.Ready(file, pages)
        } catch (_: SecurityException) {
            FilingState.Failed("This PDF is locked with a password, so the app cannot show it.")
        } catch (_: Exception) {
            files.drop(url)
            FilingState.Failed("This PDF could not be read. It may be damaged.")
        }
    }

    companion object {
        fun factory(app: AppContainer, url: String): ViewModelProvider.Factory = viewModelFactory { initializer {
            FilingViewModel(app.filingFiles, url)
        } }
    }
}
