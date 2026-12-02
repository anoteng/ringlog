package no.ringlog.app.ui.sales

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import no.ringlog.app.R
import no.ringlog.app.data.api.SalesShare
import no.ringlog.app.data.repository.SalesRepository
import javax.inject.Inject

@HiltViewModel
class ShopShareViewModel @Inject constructor(private val repo: SalesRepository) : ViewModel() {
    private val _shares = MutableStateFlow<List<SalesShare>?>(null)
    val shares = _shares.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()

    fun load() = viewModelScope.launch {
        repo.shares().fold({ _shares.value = it }, { _error.value = it.message })
    }

    fun add(username: String, level: String) = viewModelScope.launch {
        repo.addShare(username, level).fold({ _shares.value = it }, { _error.value = it.message })
    }

    fun revoke(id: Int) = viewModelScope.launch {
        repo.revokeShare(id).fold({ load() }, { _error.value = it.message })
    }

    fun clearError() { _error.value = null }
}

private val LEVELS = listOf("view", "edit", "full")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ShopShareScreen(onBack: () -> Unit, vm: ShopShareViewModel = hiltViewModel()) {
    val shares by vm.shares.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    var username by remember { mutableStateOf("") }
    var level by remember { mutableStateOf("view") }
    LaunchedEffect(Unit) { vm.load() }

    error?.let {
        AlertDialog(
            onDismissRequest = { vm.clearError() },
            title = { Text(stringResource(R.string.error)) },
            text = { Text(it) },
            confirmButton = { TextButton(onClick = { vm.clearError() }) { Text(stringResource(R.string.ok)) } },
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.share_shop)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.padding(padding).padding(16.dp).fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = username, onValueChange = { username = it },
                label = { Text(stringResource(R.string.username)) },
                singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            LEVELS.forEach { l ->
                Row(
                    Modifier.fillMaxWidth().selectable(selected = level == l, onClick = { level = l }, role = Role.RadioButton),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = level == l, onClick = null)
                    Column(Modifier.padding(start = 8.dp)) {
                        Text(shareLevelLabel(l))
                        Text(stringResource(when (l) {
                            "full" -> R.string.share_level_full_desc
                            "edit" -> R.string.share_level_edit_desc
                            else -> R.string.share_level_view_desc
                        }), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            Button(
                onClick = { vm.add(username.trim(), level); username = "" },
                enabled = username.isNotBlank(), modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.add)) }

            HorizontalDivider()
            when (val list = shares) {
                null -> CircularProgressIndicator(Modifier.align(Alignment.CenterHorizontally))
                else -> if (list.isEmpty()) {
                    Text(stringResource(R.string.no_shares), style = MaterialTheme.typography.bodySmall,
                         color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    LazyColumn {
                        items(list, key = { it.id }) { share ->
                            ListItem(
                                headlineContent = { Text(share.username) },
                                supportingContent = { Text(shareLevelLabel(share.level)) },
                                trailingContent = {
                                    IconButton(onClick = { vm.revoke(share.id) }) {
                                        Icon(Icons.Default.Delete, stringResource(R.string.revoke))
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}
