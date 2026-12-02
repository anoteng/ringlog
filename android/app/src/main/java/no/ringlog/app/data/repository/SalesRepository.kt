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
import no.ringlog.app.data.api.SalesShare
import no.ringlog.app.data.api.SalesShareRequest
import no.ringlog.app.data.api.SalesSettingsRequest
import no.ringlog.app.data.api.StockRequest
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SalesRepository @Inject constructor(
    private val api: RingLogApi,
    private val errors: ApiErrors,
) {
    private val _ownEnabled = MutableStateFlow(false)
    /** Whether the user's own shop is turned on (the switch on the account screen). */
    val ownEnabled: StateFlow<Boolean> = _ownEnabled.asStateFlow()

    private val _hasShared = MutableStateFlow(false)

    private val _showTab = MutableStateFlow(false)
    /** Show the Sales tab: own shop on, or someone shared their shop with the user. */
    val enabled: StateFlow<Boolean> = _showTab.asStateFlow()

    /** Shop being viewed: null = own, else the owner's username. */
    private var shop: String? = null
    private var shopChosen = false

    fun selectShop(value: String?) { shop = value; shopChosen = true }

    suspend fun load(): Result<SalesResponse> = errors.call {
        var resp = api.sales(shop)
        if (resp.isSuccessful) {
            var data = resp.body()!!
            val own = data.shops.firstOrNull { it.shop == null }
            // First visit with the own shop off: open the first shop shared with the user instead.
            if (!shopChosen && shop == null && own?.enabled == false) {
                data.shops.firstOrNull { it.shop != null }?.let { first ->
                    shop = first.shop
                    resp = api.sales(shop)
                    if (resp.isSuccessful) data = resp.body()!!
                }
            }
            shopChosen = true
            _ownEnabled.value = own?.enabled ?: (data.shop == null && data.settings.enabled)
            _hasShared.value = data.shops.any { it.shop != null }
            _showTab.value = _ownEnabled.value || _hasShared.value
            data
        } else throw errors.of(resp, R.string.err_load)
    }

    /** Settings of the shop being viewed. */
    suspend fun updateSettings(body: SalesSettingsRequest): Result<Unit> = updateSettings(shop, body)

    /** Turns the user's own shop on or off (account screen). */
    suspend fun setOwnEnabled(on: Boolean): Result<Unit> = updateSettings(null, SalesSettingsRequest(enabled = on))

    private suspend fun updateSettings(target: String?, body: SalesSettingsRequest): Result<Unit> = errors.call {
        val resp = api.updateSalesSettings(target, body)
        if (!resp.isSuccessful) throw errors.of(resp, R.string.err_save)
        if (target == null) body.enabled?.let {
            _ownEnabled.value = it
            _showTab.value = it || _hasShared.value
        }
    }

    suspend fun shares(): Result<List<SalesShare>> = errors.call {
        val resp = api.salesShares()
        if (resp.isSuccessful) resp.body()!! else throw errors.of(resp, R.string.err_load)
    }

    suspend fun addShare(username: String, level: String): Result<List<SalesShare>> = errors.call {
        val resp = api.addSalesShare(SalesShareRequest(username, level))
        if (resp.isSuccessful) resp.body()!! else throw errors.withServerMessage(resp, R.string.err_save)
    }

    suspend fun revokeShare(id: Int): Result<Unit> = errors.call {
        val resp = api.revokeSalesShare(id)
        if (!resp.isSuccessful) throw errors.of(resp, R.string.err_save)
    }

    suspend fun adjustStock(poolId: Int, delta: Int? = null, set: Int? = null): Result<Unit> = errors.call {
        val resp = api.adjustStock(poolId, StockRequest(delta, set))
        if (!resp.isSuccessful) throw errors.withServerMessage(resp, R.string.err_save)
    }

    suspend fun addOrder(body: NewOrderRequest): Result<SalesOrder> = errors.call {
        val resp = api.addOrder(shop, body)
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
