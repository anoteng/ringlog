package no.ringlog.app.ui.sales

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import no.ringlog.app.data.api.NewOrderRequest
import no.ringlog.app.data.api.OrderPatchRequest
import no.ringlog.app.data.api.SalesResponse
import no.ringlog.app.data.api.SalesSettingsRequest
import no.ringlog.app.data.repository.SalesRepository
import javax.inject.Inject

@HiltViewModel
class SalesViewModel @Inject constructor(private val repo: SalesRepository) : ViewModel() {

    sealed class State {
        object Loading : State()
        data class Success(val data: SalesResponse) : State()
        data class Error(val msg: String) : State()
    }

    private val _state = MutableStateFlow<State>(State.Loading)
    val state = _state.asStateFlow()

    /** True while an action (status change, stock update, ...) is running. */
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()

    private val _actionError = MutableStateFlow<String?>(null)
    val actionError = _actionError.asStateFlow()

    fun clearError() { _actionError.value = null }

    fun load(showSpinner: Boolean = true) {
        viewModelScope.launch {
            if (showSpinner || _state.value !is State.Success) _state.value = State.Loading
            repo.load().fold(
                onSuccess = { _state.value = State.Success(it) },
                onFailure = { _state.value = State.Error(it.message ?: "Error") },
            )
        }
    }

    /** Runs [block]; on success reloads quietly and calls [onDone], on failure shows the error. */
    private fun act(onDone: () -> Unit = {}, block: suspend () -> Result<*>) {
        if (_busy.value) return
        viewModelScope.launch {
            _busy.value = true
            block().fold(
                onSuccess = { onDone(); load(showSpinner = false) },
                onFailure = { _actionError.value = it.message },
            )
            _busy.value = false
        }
    }

    fun selectShop(shop: String?) {
        repo.selectShop(shop)
        load()
    }

        fun saveSettings(body: SalesSettingsRequest, onDone: () -> Unit = {}) =
        act(onDone) { repo.updateSettings(body) }

    fun adjustStock(poolId: Int, delta: Int? = null, set: Int? = null) =
        act { repo.adjustStock(poolId, delta, set) }

    fun setStatus(orderId: Int, status: String, returnsPackaging: Boolean? = null, onDone: () -> Unit = {}) =
        act(onDone) { repo.setStatus(orderId, status, returnsPackaging) }

    fun patchOrder(orderId: Int, body: OrderPatchRequest, onDone: () -> Unit = {}) =
        act(onDone) { repo.patchOrder(orderId, body) }

    fun addOrder(body: NewOrderRequest, onDone: () -> Unit) =
        act(onDone) { repo.addOrder(body) }
}
