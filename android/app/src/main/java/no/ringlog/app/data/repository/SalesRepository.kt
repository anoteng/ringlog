package no.ringlog.app.data.repository

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import no.ringlog.app.R
import no.ringlog.app.data.api.NewOrderRequest
import no.ringlog.app.data.api.OrderPatchRequest
import no.ringlog.app.data.api.OrderStatusRequest
import no.ringlog.app.data.api.RingLogApi
import no.ringlog.app.data.api.SalesOrder
import no.ringlog.app.data.api.SalesResponse
import no.ringlog.app.data.api.SalesSettingsRequest
import no.ringlog.app.data.api.StockRequest
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SalesRepository @Inject constructor(
    private val api: RingLogApi,
    private val errors: ApiErrors,
) {
    private val _enabled = MutableStateFlow(false)
    /** Whether egg sales are turned on; drives the Sales tab. */
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    suspend fun load(): Result<SalesResponse> = errors.call {
        val resp = api.sales()
        if (resp.isSuccessful) resp.body()!!.also { _enabled.value = it.settings.enabled }
        else throw errors.of(resp, R.string.err_load)
    }

    suspend fun updateSettings(body: SalesSettingsRequest): Result<Unit> = errors.call {
        val resp = api.updateSalesSettings(body)
        if (!resp.isSuccessful) throw errors.of(resp, R.string.err_save)
        body.enabled?.let { _enabled.value = it }
    }

    suspend fun adjustStock(poolId: Int, delta: Int? = null, set: Int? = null): Result<Unit> = errors.call {
        val resp = api.adjustStock(poolId, StockRequest(delta, set))
        if (!resp.isSuccessful) throw errors.withServerMessage(resp, R.string.err_save)
    }

    suspend fun addOrder(body: NewOrderRequest): Result<SalesOrder> = errors.call {
        val resp = api.addOrder(body)
        if (resp.isSuccessful) resp.body()!! else throw errors.withServerMessage(resp, R.string.err_save)
    }

    suspend fun setStatus(id: Int, status: String, returnsPackaging: Boolean? = null): Result<SalesOrder> = errors.call {
        val resp = api.setOrderStatus(id, OrderStatusRequest(status, returnsPackaging))
        if (resp.isSuccessful) resp.body()!! else throw errors.withServerMessage(resp, R.string.err_save)
    }

    suspend fun patchOrder(id: Int, body: OrderPatchRequest): Result<SalesOrder> = errors.call {
        val resp = api.patchOrder(id, body)
        if (resp.isSuccessful) resp.body()!! else throw errors.withServerMessage(resp, R.string.err_save)
    }
}
