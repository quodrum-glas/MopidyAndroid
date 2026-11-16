package co.quodrumglas.mopidyandroid.ui.browse

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import co.quodrumglas.mopidyandroid.MopidyApp
import co.quodrumglas.mopidyandroid.data.settings.ListDensity
import co.quodrumglas.mopidyandroid.data.settings.ServerSettingsRepository
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Drives the Settings view (request-timeout preference). */
class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val settings: ServerSettingsRepository =
        (application as MopidyApp).settingsRepository

    /** Current per-call request timeout (ms). */
    val requestTimeoutMs: StateFlow<Long> = settings.requestTimeoutMs.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ServerSettingsRepository.DEFAULT_REQUEST_TIMEOUT_MS,
    )

    fun setRequestTimeoutMs(value: Long) {
        viewModelScope.launch { settings.setRequestTimeoutMs(value) }
    }

    /** Current list density. */
    val listDensity: StateFlow<ListDensity> = settings.listDensity.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ListDensity.MEDIUM,
    )

    fun setListDensity(density: ListDensity) {
        viewModelScope.launch { settings.setListDensity(density) }
    }

    companion object {
        /** The selectable timeout options (ms), matching mopidy-mobile. */
        val TIMEOUT_OPTIONS_MS = listOf(5_000L, 10_000L, 15_000L, 30_000L, 60_000L)
    }
}
