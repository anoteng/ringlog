package no.ringlog.app.ui.share

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import no.ringlog.app.data.api.Share
import no.ringlog.app.data.repository.FlockRepository
import no.ringlog.app.data.repository.HatchRepository
import javax.inject.Inject

enum class ShareTarget { FLOCK, HATCH }

@HiltViewModel
class ShareViewModel @Inject constructor(
    private val flocks: FlockRepository,
    private val hatches: HatchRepository,
) : ViewModel() {

    sealed class SharesState {
        object Loading : SharesState()
        data class Success(val shares: List<Share>) : SharesState()
        data class Error(val msg: String) : SharesState()
    }

    private val _state = MutableStateFlow<SharesState>(SharesState.Loading)
    val state = _state.asStateFlow()

    private val _actionError = MutableStateFlow<String?>(null)
    val actionError = _actionError.asStateFlow()

    private suspend fun fetch(t: ShareTarget, id: Int) =
        if (t == ShareTarget.FLOCK) flocks.getShares(id) else hatches.getShares(id)

    fun load(t: ShareTarget, id: Int) {
        viewModelScope.launch {
            _state.value = SharesState.Loading
            fetch(t, id).fold(
                onSuccess = { _state.value = SharesState.Success(it) },
                onFailure = { _state.value = SharesState.Error(it.message ?: "Error") },
            )
        }
    }

    fun addShare(t: ShareTarget, id: Int, username: String, canEdit: Boolean) {
        viewModelScope.launch {
            val r = if (t == ShareTarget.FLOCK) flocks.addShare(id, username, canEdit)
                    else hatches.addShare(id, username, canEdit)
            r.fold(onSuccess = { load(t, id) }, onFailure = { _actionError.value = it.message })
        }
    }

    fun revokeShare(t: ShareTarget, id: Int, shareId: Int) {
        viewModelScope.launch {
            val r = if (t == ShareTarget.FLOCK) flocks.revokeShare(id, shareId)
                    else hatches.revokeShare(id, shareId)
            r.fold(onSuccess = { load(t, id) }, onFailure = { _actionError.value = it.message })
        }
    }

    fun clearError() { _actionError.value = null }
}
