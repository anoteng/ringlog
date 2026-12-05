package no.ringlog.app.ui.sales

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import no.ringlog.app.R
import no.ringlog.app.data.api.NewOrderRequest
import no.ringlog.app.data.api.OrderPatchRequest
import no.ringlog.app.ui.components.ErrorScreen
import no.ringlog.app.ui.components.LoadingScreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SalesOrderFormScreen(onBack: () -> Unit, orderId: Int? = null, vm: SalesViewModel = hiltViewModel()) {
    val state by vm.state.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()
    val actionError by vm.actionError.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.load() }

    actionError?.let { msg ->
        AlertDialog(
            onDismissRequest = { vm.clearError() },
            title = { Text(stringResource(R.string.error)) },
            text = { Text(msg) },
            confirmButton = { TextButton(onClick = { vm.clearError() }) { Text(stringResource(R.string.ok)) } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (orderId == null) R.string.new_order else R.string.edit_order)) },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back)) }
                },
            )
        }
    ) { padding ->
        Box(Modifier.padding(padding)) {
            when (val s = state) {
                is SalesViewModel.State.Loading -> LoadingScreen()
                is SalesViewModel.State.Error -> ErrorScreen(s.msg) { vm.load() }
                is SalesViewModel.State.Success -> {
                    val edit = orderId?.let { id -> s.data.orders.firstOrNull { it.id == id } }
                    // Product, quantity and packaging are fixed once delivered/cancelled or while
                    // a Vipps payment is started or reserved (the server enforces the same).
                    val itemsEditable = edit == null || (edit.status in listOf("waiting", "ready") &&
                        edit.payment !in listOf("pending", "reserved"))
                    val products = s.data.pools.flatMap { it.products }
                        .filter { it.active || it.id == edit?.product_id }
                    var productId by remember(edit?.id) { mutableStateOf(edit?.product_id ?: products.firstOrNull()?.id) }
                    var quantity by remember(edit?.id) { mutableStateOf((edit?.quantity ?: 1).toString()) }
                    var name by remember(edit?.id) { mutableStateOf(edit?.customer_name.orEmpty()) }
                    var phone by remember(edit?.id) { mutableStateOf(edit?.customer_phone.orEmpty()) }
                    var email by remember(edit?.id) { mutableStateOf(edit?.customer_email.orEmpty()) }
                    var meet by remember(edit?.id) { mutableStateOf(edit?.delivery == "meet") }
                    var place by remember(edit?.id) { mutableStateOf(edit?.delivery_note.orEmpty()) }
                    var returns by remember(edit?.id) { mutableStateOf(edit?.returns_packaging ?: false) }
                    var note by remember(edit?.id) { mutableStateOf(edit?.seller_note.orEmpty()) }
                    var expanded by remember { mutableStateOf(false) }
                    val product = products.firstOrNull { it.id == productId }
                    val qty = quantity.trim().toIntOrNull()

                    if (orderId != null && edit == null) {
                        ErrorScreen(stringResource(R.string.order_not_found)) { vm.load() }
                    } else Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (!itemsEditable && edit != null) {
                            Text(stringResource(if (edit.status in listOf("delivered", "cancelled"))
                                     R.string.items_locked_done else R.string.items_locked_payment),
                                 style = MaterialTheme.typography.bodySmall,
                                 color = MaterialTheme.colorScheme.onSurfaceVariant)
                        } else if (edit?.status == "ready") {
                            Text(stringResource(R.string.items_ready_stock),
                                 style = MaterialTheme.typography.bodySmall,
                                 color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        ExposedDropdownMenuBox(expanded = expanded && itemsEditable,
                                               onExpandedChange = { expanded = it && itemsEditable }) {
                            OutlinedTextField(
                                value = product?.let { "${it.name} — ${formatKr(it.price)}" } ?: "",
                                onValueChange = {}, readOnly = true, enabled = itemsEditable,
                                label = { Text(stringResource(R.string.product)) },
                                trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
                                modifier = Modifier.fillMaxWidth().menuAnchor(),
                            )
                            ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                                products.forEach { p ->
                                    DropdownMenuItem(
                                        text = { Text("${p.name} — ${formatKr(p.price)}") },
                                        onClick = { productId = p.id; expanded = false },
                                    )
                                }
                            }
                        }
                        OutlinedTextField(quantity, { quantity = it }, singleLine = true, enabled = itemsEditable,
                            label = { Text(stringResource(R.string.quantity_packs)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth())
                        if (product?.price_return != null) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.packaging_returned) + " (${formatKr(product.price_return)})",
                                     Modifier.weight(1f))
                                Switch(checked = returns, onCheckedChange = { returns = it }, enabled = itemsEditable)
                            }
                        }
                        OutlinedTextField(name, { name = it }, singleLine = true,
                            label = { Text(stringResource(R.string.customer_name)) }, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(phone, { phone = it }, singleLine = true,
                            label = { Text(stringResource(R.string.phone)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                            modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(email, { email = it }, singleLine = true,
                            label = { Text(stringResource(R.string.email)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                            modifier = Modifier.fillMaxWidth())
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = !meet, onClick = { meet = false }, label = { Text(stringResource(R.string.pickup)) })
                            FilterChip(selected = meet, onClick = { meet = true }, label = { Text(stringResource(R.string.delivery_meet)) })
                        }
                        if (meet) {
                            OutlinedTextField(place, { place = it }, singleLine = true,
                                label = { Text(stringResource(R.string.delivery_place)) }, modifier = Modifier.fillMaxWidth())
                        }
                        OutlinedTextField(note, { note = it }, minLines = 2,
                            label = { Text(stringResource(R.string.private_note)) }, modifier = Modifier.fillMaxWidth())
                        Button(
                            onClick = {
                                if (edit != null) {
                                    vm.patchOrder(edit.id, OrderPatchRequest(
                                        product_id = if (itemsEditable) productId else null,
                                        quantity = if (itemsEditable) qty else null,
                                        returns_packaging = if (itemsEditable) returns else null,
                                        customer_name = name.trim(), customer_phone = phone.trim(),
                                        customer_email = email.trim(),
                                        delivery = if (meet) "meet" else "pickup",
                                        delivery_note = place.trim(), seller_note = note.trim(),
                                    ), onDone = onBack)
                                } else vm.addOrder(NewOrderRequest(
                                    product_id = productId!!, quantity = qty!!, returns_packaging = returns,
                                    customer_name = name.trim(), customer_phone = phone.trim().ifBlank { null },
                                    customer_email = email.trim().ifBlank { null },
                                    delivery = if (meet) "meet" else "pickup",
                                    delivery_note = place.trim().ifBlank { null },
                                    seller_note = note.trim().ifBlank { null },
                                ), onDone = onBack)
                            },
                            enabled = !busy && productId != null && qty != null && qty > 0 && name.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                        ) { Text(stringResource(if (edit != null) R.string.save else R.string.add)) }
                    }
                }
            }
        }
    }
}
