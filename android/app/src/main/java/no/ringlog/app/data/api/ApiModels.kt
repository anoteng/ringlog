package no.ringlog.app.data.api

data class LoginRequest(val username: String, val password: String, val device_name: String = "Android")
data class RegisterRequest(val username: String, val password: String, val email: String? = null, val device_name: String = "Android")
data class LoginResponse(val token: String, val username: String, val user_id: Int)
data class MeResponse(val id: Int, val username: String, val lang: String)

data class Flock(
    val id: Int,
    val name: String,
    val description: String?,
    val owner_username: String?,
    val can_edit: Boolean,
    val bird_count: Int?,
    val birds: List<Bird>? = null,
    val allow_ring_reuse: Boolean = false,
    val is_owner: Boolean = false,
)

data class FlocksResponse(val owned: List<Flock>, val shared: List<Flock>)

data class FlockPatchRequest(val allow_ring_reuse: Boolean? = null)

data class BatchBirdRequest(
    val ring_prefix: String? = null,
    val ring_start: Int? = null,
    val male_count: Int = 0,
    val female_count: Int = 0,
    val unknown_count: Int = 0,
    val species: String = "chicken",
    val breed: String? = null,
    val birth_date: String? = null,
)

data class BatchBirdResponse(val added: Int, val skipped: Int)

data class Bird(
    val id: Int,
    val flock_id: Int,
    val ring_number: String,
    val name: String?,
    val species: String,
    val breed: String?,
    val breed_mix: String?,
    val sex: String,
    val birth_date: String?,
    val birth_approximate: Boolean,
    val notes: String?,
    val is_dead: Boolean,
    val death_date: String?,
    val is_sold: Boolean,
    val sold_date: String?,
    val has_image: Boolean,
    val notes_list: List<BirdNote>? = null,
    val can_edit: Boolean = false,
    val is_owner: Boolean = false,
)

data class BirdNote(val id: Int, val bird_id: Int? = null, val note_date: String, val content: String)

data class LogEntry(
    val log_date: String,
    val eggs_collected: Int?,
    val light_hours: Float?,
    val bedding_changed: Boolean,
    val notes: String?,
)

data class LogUpsertRequest(
    val eggs_collected: Int?,
    val light_hours: Float?,
    val bedding_changed: Boolean,
    val notes: String?,
)

data class Hatch(
    val id: Int,
    val name: String?,
    val species: String,
    val start_datetime: String,
    val incubation_days: Int,
    val lockdown_day: Int,
    val humidity_incubation: Float?,
    val humidity_lockdown: Float?,
    val egg_count: Int?,
    val eggs_brooder: Int?,
    val eggs_discarded: Int?,
    val eggs_hatched: Int?,
    val notes: String?,
    val owner_id: Int,
    val can_edit: Boolean = true,
    val is_owner: Boolean = false,
    val is_finished: Boolean = false,
    val timeline: HatchTimeline?,
)

data class HatchTimeline(
    val status: String,
    val days_remaining: Int?,
    val progress_pct: Int?,
    val lockdown_dt: String?,
    val hatch_dt: String?,
)

data class HatchesResponse(val owned: List<Hatch>, val shared: List<Hatch>, val completed: List<Hatch> = emptyList())

data class ReportStats(
    val total_eggs: Int,
    val avg_eggs_per_day: Float,
    val best_day: Int,
    val days_logged: Int,
)

data class ReportEntry(
    val log_date: String,
    val eggs_collected: Int?,
    val light_hours: Float?,
    val bedding_changed: Boolean,
    val laying_hens: Int?,
)

data class FlockReport(
    val days: Int,
    val laying_count: Int,
    val stats: ReportStats,
    val logs: List<ReportEntry>,
)

data class HatchRequest(
    val name: String?,
    val species: String,
    val start_datetime: String,
    val incubation_days: Int,
    val lockdown_day: Int,
    val humidity_incubation: Float?,
    val humidity_lockdown: Float?,
    val egg_count: Int?,
    val eggs_brooder: Int?,
    val eggs_discarded: Int?,
    val eggs_hatched: Int?,
    val notes: String?,
)

data class HatchCreateResponse(val id: Int, val name: String?, val species: String)

data class HatchFinishRequest(
    val eggs_hatched: Int?,
    val eggs_brooder: Int?,
    val eggs_discarded: Int?,
    val flock_id: Int?,
    val new_flock_name: String?,
    val ring_prefix: String?,
    val ring_start: Int?,
    val birth_date: String?,
    val breed: String?,
)

data class HatchFinishResponse(val ok: Boolean, val flock_id: Int?, val created_bird_ids: List<Int>)

data class Share(val id: Int, val username: String, val can_edit: Boolean)
data class ShareRequest(val username: String, val can_edit: Boolean)

data class OkResponse(val ok: Boolean, val error: String? = null)
data class ErrorResponse(val error: String)

// --- Egg sales ---

data class SalesSettings(
    val enabled: Boolean,
    val shop_name: String = "",
    val intro: String,
    val contact_info: String,
    val notify: Boolean,
    val mail_failed_at: String? = null,
)

data class SalesProduct(
    val id: Int,
    val name: String,
    val pack_size: Int,
    val price: Int,              // øre
    val price_return: Int?,      // øre; null = no discount for returned packaging
    val active: Boolean,
)

data class SalesPool(
    val id: Int,
    val name: String,
    val stock: Int,
    val saleable_pct: Int,
    val rate: Double,
    val suggested_add: Int,
    val products: List<SalesProduct>,
)

data class SalesOrder(
    val id: Int,
    val status: String,          // waiting, ready, delivered, cancelled
    val source: String,          // web, manual
    val product_id: Int,
    val product_name: String,
    val pool_id: Int,
    val pool_name: String,
    val quantity: Int,
    val eggs: Int,
    val returns_packaging: Boolean,
    val amount: Int,             // øre
    val customer_name: String,
    val customer_email: String?,
    val customer_phone: String?,
    val delivery: String,        // pickup, meet
    val delivery_note: String?,
    val customer_note: String?,
    val seller_note: String?,
    val created_at: String?,
    val queued_at: String?,
    val ready_at: String?,
    val delivered_at: String?,
    val cancelled_at: String?,
    val position: Int?,
    val est_date: String?,
    val est_override: String?,
    val payment: String? = null,        // pending, reserved, paid, refunded, released, failed
    val payment_label: String? = null,  // localized by the server
    val pay_reserved: Int = 0,
    val pay_captured: Int = 0,
)

data class SalesResponse(
    val settings: SalesSettings,
    val public_url: String,
    val shop: String? = null,       // null = the user's own shop
    val shop_name: String = "",
    val level: String = "owner",    // view, edit, full, owner
    val shops: List<SalesShop> = emptyList(),
    val pools: List<SalesPool>,
    val orders: List<SalesOrder>,
)

data class SalesShop(val shop: String?, val name: String, val level: String, val enabled: Boolean = false)

data class SalesShare(val id: Int, val username: String, val level: String)
data class SalesShareRequest(val username: String, val level: String)

/** True if [level] includes [need] (view < edit < full < owner). */
fun salesCan(level: String, need: String): Boolean {
    val order = listOf("view", "edit", "full", "owner")
    return order.indexOf(level) >= order.indexOf(need) && order.indexOf(need) >= 0
}

data class SalesSettingsRequest(
    val enabled: Boolean? = null,
    val shop_name: String? = null,
    val intro: String? = null,
    val contact_info: String? = null,
    val notify: Boolean? = null,
)

data class StockRequest(val delta: Int? = null, val set: Int? = null)

data class NewOrderRequest(
    val product_id: Int,
    val quantity: Int,
    val returns_packaging: Boolean,
    val customer_name: String,
    val customer_phone: String?,
    val customer_email: String?,
    val delivery: String,
    val delivery_note: String?,
    val seller_note: String?,
)

data class OrderStatusRequest(val status: String, val returns_packaging: Boolean? = null)

/** est_override: "" clears it, null leaves it unchanged. */
data class OrderPatchRequest(
    val est_override: String? = null,
    val seller_note: String? = null,
    val returns_packaging: Boolean? = null,
    val product_id: Int? = null,
    val quantity: Int? = null,
    val customer_name: String? = null,
    val customer_email: String? = null,   // "" clears (kept for web orders)
    val customer_phone: String? = null,
    val delivery: String? = null,
    val delivery_note: String? = null,
)
