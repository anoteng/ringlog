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
import no.ringlog.app.ui.components.ErrorScreen
import no.ringlog.app.ui.components.LoadingScreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SalesOrderFormScreen(onBack: () -> Unit, vm: SalesViewModel = hiltViewModel()) {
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
                title = { Text(stringResource(R.string.new_order)) },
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
                    val products = s.data.pools.flatMap { it.products }.filter { it.active }
                    var productId by remember { mutableStateOf(products.firstOrNull()?.id) }
                    var quantity by remember { mutableStateOf("1") }
                    var name by remember { mutableStateOf("") }
                    var phone by remember { mutableStateOf("") }
                    var email by remember { mutableStateOf("") }
                    var meet by remember { mutableStateOf(false) }
                    var place by remember { mutableStateOf("") }
                    var returns by remember { mutableStateOf(false) }
                    var note by remember { mutableStateOf("") }
                    var expanded by remember { mutableStateOf(false) }
                    val product = products.firstOrNull { it.id == productId }
                    val qty = quantity.trim().toIntOrNull()

                    Column(
                        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
                            OutlinedTextField(
                                value = product?.let { "${it.name} — ${formatKr(it.price)}" } ?: "",
                                onValueChange = {}, readOnly = true,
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
                        OutlinedTextField(quantity, { quantity = it }, singleLine = true,
                            label = { Text(stringResource(R.string.quantity_packs)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth())
                        if (product?.price_return != null) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.packaging_returned) + " (${formatKr(product.price_return)})",
                                     Modifier.weight(1f))
                                Switch(checked = returns, onCheckedChange = { returns = it })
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
                                vm.addOrder(NewOrderRequest(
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
                        ) { Text(stringResource(R.string.add)) }
                    }
                }
            }
        }
    }
}
