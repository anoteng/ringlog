package no.ringlog.app.ui.sales

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import no.ringlog.app.R
import no.ringlog.app.data.api.OrderPatchRequest
import no.ringlog.app.data.api.SalesOrder
import no.ringlog.app.data.api.SalesPool
import no.ringlog.app.data.api.SalesResponse
import no.ringlog.app.data.api.SalesSettings
import no.ringlog.app.data.api.SalesSettingsRequest
import no.ringlog.app.data.api.salesCan
import no.ringlog.app.ui.components.DatePickerField
import no.ringlog.app.ui.components.ErrorScreen
import no.ringlog.app.ui.components.LoadingScreen
import no.ringlog.app.ui.components.SectionHeader
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.IsoFields

private const val SETUP_URL = "https://ringlog.no/sales/setup"

fun formatKr(ore: Int): String {
    val kr = ore / 100
    val rest = ore % 100
    return if (rest == 0) "$kr kr" else "$kr,${"%02d".format(rest)} kr"
}

@Composable
fun estLabel(iso: String?): String {
    val d = iso?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        ?: return stringResource(R.string.est_unknown)
    if (!d.isAfter(LocalDate.now())) return stringResource(R.string.est_now)
    return stringResource(R.string.est_week, d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR),
                          d.format(DateTimeFormatter.ofPattern("d. MMM")))
}

@Composable
private fun statusLabel(status: String): String = stringResource(when (status) {
    "ready"     -> R.string.status_ready
    "delivered" -> R.string.status_delivered
    "cancelled" -> R.string.status_cancelled
    else        -> R.string.status_waiting
})

private fun Context.open(uri: String, action: String = Intent.ACTION_VIEW) =
    runCatching { startActivity(Intent(action, Uri.parse(uri))) }

private fun Context.shareText(text: String) = runCatching {
    startActivity(Intent.createChooser(
        Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SalesScreen(onNewOrder: () -> Unit, onShareShop: () -> Unit, onEditOrder: (Int) -> Unit,
                vm: SalesViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val actionError by vm.actionError.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(Unit) { vm.load(showSpinner = false) }

    val data = (state as? SalesViewModel.State.Success)?.data
    val level = data?.level ?: "owner"
    val canEdit = salesCan(level, "edit")
    var shopMenu by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var stockPool by remember { mutableStateOf<SalesPool?>(null) }
    var openOrderId by remember { mutableStateOf<Int?>(null) }

    actionError?.let { msg ->
        AlertDialog(
            onDismissRequest = { vm.clearError() },
            title = { Text(stringResource(R.string.error)) },
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = { vm.clearError() }) { Text(stringResource(R.string.ok)) } },
        )
    }
    if (showSettings && data != null) {
        SettingsDialog(data.settings, onDismiss = { showSettings = false }) {
            vm.saveSettings(it) { showSettings = false }
        }
    }
    stockPool?.let { pool ->
        StockDialog(pool, onDismiss = { stockPool = null }) { delta, set ->
            vm.adjustStock(pool.id, delta, set); stockPool = null
        }
    }
    val openOrder = data?.orders?.firstOrNull { it.id == openOrderId }
    if (openOrder != null) {
        OrderSheet(openOrder, busy, vm, canEdit, onDismiss = { openOrderId = null },
                   onEdit = { openOrderId = null; onEditOrder(openOrder.id) })
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (data != null && data.shops.size > 1) {
                        Box {
                            TextButton(onClick = { shopMenu = true }) {
                                Text(data.shop_name.ifEmpty { stringResource(R.string.egg_sales) },
                                     style = MaterialTheme.typography.titleLarge, maxLines = 1)
                                Icon(Icons.Default.ArrowDropDown, null)
                            }
                            DropdownMenu(expanded = shopMenu, onDismissRequest = { shopMenu = false }) {
                                data.shops.forEach { shop ->
                                    DropdownMenuItem(
                                        text = {
                                            Column {
                                                Text(shop.name)
                                                if (shop.shop != null) Text(shareLevelLabel(shop.level),
                                                    style = MaterialTheme.typography.bodySmall)
                                            }
                                        },
                                        onClick = { shopMenu = false; vm.selectShop(shop.shop) },
                                    )
                                }
                            }
                        }
                    } else Text(stringResource(R.string.egg_sales))
                },
                actions = {
                    if (data?.settings?.enabled == true) {
                        IconButton(onClick = { context.shareText(data.public_url) }) {
                            Icon(Icons.Default.Share, stringResource(R.string.share_order_page))
                        }
                    }
                    IconButton(onClick = { vm.load(showSpinner = false) }) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.retry))
                    }
                    if (level == "owner") {
                        IconButton(onClick = onShareShop) {
                            Icon(Icons.Default.PersonAdd, stringResource(R.string.share_shop))
                        }
                    }
                    if (salesCan(level, "full")) {
                        IconButton(onClick = { showSettings = true }, enabled = data != null) {
                            Icon(Icons.Default.Settings, stringResource(R.string.sales_settings))
                        }
                    }
                },
            )
        },
        floatingActionButton = {
            if (data != null && canEdit && data.pools.any { p -> p.products.any { it.active } }) {
                FloatingActionButton(onClick = onNewOrder) {
                    Icon(Icons.Default.Add, stringResource(R.string.new_order))
                }
            }
        },
    ) { padding ->
        Box(Modifier.padding(padding)) {
            when (val s = state) {
                is SalesViewModel.State.Loading -> LoadingScreen()
                is SalesViewModel.State.Error -> ErrorScreen(s.msg) { vm.load() }
                is SalesViewModel.State.Success -> SalesContent(
                    s.data, busy,
                    onEnable = { vm.saveSettings(SalesSettingsRequest(enabled = true)) },
                    onStock = { if (canEdit) stockPool = it },
                    onOrder = { openOrderId = it.id },
                    onOpenWeb = { context.open(SETUP_URL + (s.data.shop?.let { "?shop=" + Uri.encode(it) } ?: "")) },
                )
            }
        }
    }
}

@Composable
private fun SalesContent(
    data: SalesResponse,
    busy: Boolean,
    onEnable: () -> Unit,
    onStock: (SalesPool) -> Unit,
    onOrder: (SalesOrder) -> Unit,
    onOpenWeb: () -> Unit,
) {
    val ready = data.orders.filter { it.status == "ready" }
    val waiting = data.orders.filter { it.status == "waiting" }
    val done = data.orders.filter { it.status == "delivered" || it.status == "cancelled" }
        .sortedByDescending { it.delivered_at ?: it.cancelled_at }
    var showDone by remember { mutableStateOf(false) }

    LazyColumn(contentPadding = PaddingValues(bottom = 88.dp)) {
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        if (data.settings.mail_failed_at != null) {
            item {
                Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                     colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Text(stringResource(R.string.mail_failed_warning), Modifier.padding(16.dp),
                         color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
        }
        if (!data.settings.enabled && data.level == "owner") {
            item {
                Card(Modifier.fillMaxWidth().padding(16.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.sales_off_hint))
                        Button(onClick = onEnable, enabled = !busy) { Text(stringResource(R.string.sales_enable)) }
                    }
                }
            }
        }
        if (data.pools.isEmpty() && salesCan(data.level, "full")) {
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.sales_setup_web))
                    OutlinedButton(onClick = onOpenWeb) { Text(stringResource(R.string.open_website)) }
                }
            }
        }
        items(data.pools, key = { "pool${it.id}" }) { pool ->
            PoolCard(pool, busy, salesCan(data.level, "edit")) { onStock(pool) }
        }

        if (ready.isNotEmpty()) {
            item { SectionHeader(stringResource(R.string.section_ready)) }
            items(ready, key = { it.id }) { OrderRow(it) { onOrder(it) } }
        }
        item { SectionHeader(stringResource(R.string.section_waiting)) }
        if (waiting.isEmpty()) {
            item {
                Text(stringResource(R.string.no_orders), Modifier.padding(horizontal = 16.dp),
                     color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            }
        }
        items(waiting, key = { it.id }) { OrderRow(it) { onOrder(it) } }
        if (done.isNotEmpty()) {
            item {
                TextButton(onClick = { showDone = !showDone }, Modifier.padding(start = 4.dp, top = 8.dp)) {
                    Text(stringResource(R.string.section_done) + " (${done.size})")
                }
            }
            if (showDone) items(done, key = { it.id }) { OrderRow(it) { onOrder(it) } }
        }
        if (data.pools.isNotEmpty() && salesCan(data.level, "full")) {
            item {
                TextButton(onClick = onOpenWeb, Modifier.padding(start = 4.dp, top = 16.dp)) {
                    Text(stringResource(R.string.edit_products_web))
                }
            }
        }
    }
}

@Composable
private fun PoolCard(pool: SalesPool, busy: Boolean, canEdit: Boolean, onStock: () -> Unit) {
    Card(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(pool.name, style = MaterialTheme.typography.titleMedium)
                Text(pluralStringResource(R.plurals.eggs_in_stock, pool.stock, pool.stock),
                     style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                Text(stringResource(R.string.rate_per_day, "%.1f".format(pool.rate)),
                     style = MaterialTheme.typography.bodySmall,
                     color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            }
            if (canEdit) FilledTonalButton(onClick = onStock, enabled = !busy) { Text(stringResource(R.string.add_eggs)) }
        }
    }
}

@Composable
private fun OrderRow(o: SalesOrder, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        leadingContent = o.position?.let { { Text("#$it", fontWeight = FontWeight.SemiBold) } },
        headlineContent = { Text(o.customer_name) },
        supportingContent = {
            val returnsText = if (o.returns_packaging) " · " + stringResource(R.string.returns_short) else ""
            Column {
                Text("${o.quantity} × ${o.product_name} · ${formatKr(o.amount)}$returnsText")
                o.payment_label?.takeIf { it.isNotEmpty() }?.let { PaymentText(o, it) }
            }
        },
        trailingContent = {
            Text(if (o.status == "waiting") estLabel(o.est_date) else statusLabel(o.status),
                 style = MaterialTheme.typography.bodySmall)
        },
    )
}

@Composable
private fun PaymentText(o: SalesOrder, label: String) {
    val ok = o.payment == "reserved" || o.payment == "paid"
    Text(label, style = MaterialTheme.typography.bodySmall,
         color = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun StockDialog(pool: SalesPool, onDismiss: () -> Unit, onSave: (Int?, Int?) -> Unit) {
    var setMode by remember { mutableStateOf(false) }
    var value by remember { mutableStateOf(if (pool.suggested_add > 0) pool.suggested_add.toString() else "") }
    val number = value.trim().toIntOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(pool.name) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(selected = !setMode, onClick = { setMode = false },
                               label = { Text(stringResource(R.string.add_eggs)) })
                    Spacer(Modifier.width(8.dp))
                    FilterChip(selected = setMode, onClick = { setMode = true; value = pool.stock.toString() },
                               label = { Text(stringResource(R.string.set_stock)) })
                }
                OutlinedTextField(
                    value = value, onValueChange = { value = it }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    label = { Text(stringResource(if (setMode) R.string.set_stock else R.string.add_eggs)) },
                )
                if (!setMode) {
                    Text(stringResource(R.string.stock_suggestion, pool.suggested_add),
                         style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(enabled = number != null && (!setMode || number >= 0),
                       onClick = { if (setMode) onSave(null, number) else onSave(number, null) }) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun SettingsDialog(settings: SalesSettings, onDismiss: () -> Unit, onSave: (SalesSettingsRequest) -> Unit) {
    var enabled by remember { mutableStateOf(settings.enabled) }
    var shopName by remember { mutableStateOf(settings.shop_name) }
    var intro by remember { mutableStateOf(settings.intro) }
    var contact by remember { mutableStateOf(settings.contact_info) }
    var notify by remember { mutableStateOf(settings.notify) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.sales_settings)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.sales_enable), Modifier.weight(1f))
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
                OutlinedTextField(shopName, { shopName = it }, label = { Text(stringResource(R.string.seller_name)) },
                                  supportingText = { Text(stringResource(R.string.seller_name_hint)) },
                                  singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(intro, { intro = it }, label = { Text(stringResource(R.string.order_page_text)) },
                                  minLines = 3, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(contact, { contact = it }, label = { Text(stringResource(R.string.contact_info)) },
                                  supportingText = { Text(stringResource(R.string.contact_info_hint)) },
                                  minLines = 2, modifier = Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.notify_me), Modifier.weight(1f))
                    Switch(checked = notify, onCheckedChange = { notify = it })
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(SalesSettingsRequest(enabled, shopName, intro, contact, notify)) }) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OrderSheet(o: SalesOrder, busy: Boolean, vm: SalesViewModel, canEdit: Boolean,
                       onDismiss: () -> Unit, onEdit: () -> Unit) {
    val context = LocalContext.current
    var returns by remember(o.id, o.returns_packaging) { mutableStateOf(o.returns_packaging) }
    var note by remember(o.id) { mutableStateOf(o.seller_note.orEmpty()) }
    var est by remember(o.id) { mutableStateOf(o.est_override.orEmpty()) }
    var confirmCancel by remember { mutableStateOf(false) }

    if (confirmCancel) {
        AlertDialog(
            onDismissRequest = { confirmCancel = false },
            text = { Text(stringResource(R.string.cancel_order_confirm, o.customer_name)) },
            confirmButton = {
                TextButton(onClick = { confirmCancel = false; vm.setStatus(o.id, "cancelled", onDone = onDismiss) }) {
                    Text(stringResource(R.string.action_cancel_order))
                }
            },
            dismissButton = { TextButton(onClick = { confirmCancel = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(o.customer_name, style = MaterialTheme.typography.titleLarge)
            Text("${o.quantity} × ${o.product_name} · ${formatKr(o.amount)}", style = MaterialTheme.typography.bodyLarge)
            o.payment_label?.takeIf { it.isNotEmpty() }?.let { PaymentText(o, it) }
            Text(statusLabel(o.status) +
                 (if (o.status == "waiting") " · #${o.position ?: "-"} · " +
                     stringResource(R.string.estimated, estLabel(o.est_date)) else ""),
                 style = MaterialTheme.typography.bodyMedium)
            Text(stringResource(if (o.delivery == "meet") R.string.delivery_meet else R.string.pickup) +
                 (o.delivery_note?.let { ": $it" } ?: ""))
            if (o.source == "manual") {
                Text(stringResource(R.string.manual_order), style = MaterialTheme.typography.bodySmall,
                     color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            }
            o.customer_note?.let {
                Text(stringResource(R.string.customer_message) + ": " + it, style = MaterialTheme.typography.bodyMedium)
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                o.customer_phone?.let { phone ->
                    OutlinedButton(onClick = { context.open("tel:$phone", Intent.ACTION_DIAL) }) { Text(stringResource(R.string.call)) }
                    OutlinedButton(onClick = { context.open("smsto:$phone", Intent.ACTION_SENDTO) }) { Text(stringResource(R.string.send_sms)) }
                }
                o.customer_email?.let { email ->
                    OutlinedButton(onClick = { context.open("mailto:$email", Intent.ACTION_SENDTO) }) { Text(stringResource(R.string.send_email)) }
                }
            }

            if (canEdit) {
            OutlinedButton(onClick = onEdit, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.edit_order))
            }
            HorizontalDivider()
            when (o.status) {
                "waiting" -> {
                    Button(onClick = { vm.setStatus(o.id, "ready", onDone = onDismiss) }, enabled = !busy,
                           modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_mark_ready)) }
                    OutlinedButton(onClick = { vm.setStatus(o.id, "delivered", returns, onDone = onDismiss) }, enabled = !busy,
                                   modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_delivered)) }
                }
                "ready" -> {
                    Button(onClick = { vm.setStatus(o.id, "delivered", returns, onDone = onDismiss) }, enabled = !busy,
                           modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_delivered)) }
                    OutlinedButton(onClick = { vm.setStatus(o.id, "waiting", onDone = onDismiss) }, enabled = !busy,
                                   modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_back_to_queue)) }
                }
                "delivered" -> {
                    OutlinedButton(onClick = { vm.setStatus(o.id, "ready", onDone = onDismiss) }, enabled = !busy,
                                   modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_undo_delivery)) }
                }
            }
            if (o.status == "waiting" || o.status == "ready") {
                TextButton(onClick = { confirmCancel = true }, enabled = !busy,
                           colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text(stringResource(R.string.action_cancel_order))
                }
            }

            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.packaging_returned), Modifier.weight(1f))
                Switch(checked = returns, onCheckedChange = { returns = it })
            }
            if (o.status == "waiting") {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    DatePickerField(value = est, onValueChange = { est = it },
                                    label = { Text(stringResource(R.string.est_override)) },
                                    modifier = Modifier.weight(1f))
                    if (est.isNotEmpty()) TextButton(onClick = { est = "" }) { Text(stringResource(R.string.clear)) }
                }
            }
            OutlinedTextField(note, { note = it }, label = { Text(stringResource(R.string.private_note)) },
                              minLines = 2, modifier = Modifier.fillMaxWidth())
            Button(
                onClick = {
                    vm.patchOrder(o.id, OrderPatchRequest(
                        est_override = if (o.status == "waiting") est else null,
                        seller_note = note, returns_packaging = returns), onDone = onDismiss)
                },
                enabled = !busy, modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.save)) }
            }
        }
    }
}

@Composable
fun shareLevelLabel(level: String): String = stringResource(when (level) {
    "full" -> R.string.share_level_full
    "edit" -> R.string.share_level_edit
    "owner" -> R.string.share_level_owner
    else -> R.string.share_level_view
})
