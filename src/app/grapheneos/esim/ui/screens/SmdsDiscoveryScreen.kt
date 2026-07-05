package app.grapheneos.esim.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.grapheneos.esim.R
import app.grapheneos.esim.service.DiscoveredProfile
import app.grapheneos.esim.ui.DiscoveryUiState
import app.grapheneos.esim.ui.DownloadViewModel

// SM-DS discovery screen. Explicitly user-driven: nothing hits the
// network until the user taps "Check for profiles". The screen shows the
// discovery-server address (which receives the EID) up front so the user
// knows what they are contacting.

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SmdsDiscoveryScreen(
    view_model: DownloadViewModel,
    on_back: () -> Unit,
    on_download: (DiscoveredProfile) -> Unit,
) {
    val state by view_model.discovery.collectAsState()
    // Recomputed on each recomposition triggered by the advanced dialog
    // dismissing, so an edited SM-DS address is reflected immediately.
    val menu_open = remember { mutableStateOf(false) }
    val advanced_open = remember { mutableStateOf(false) }
    val server = view_model.smds_address()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.smds_title)) },
                navigationIcon = {
                    IconButton(onClick = on_back) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.content_desc_back),
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { menu_open.value = true }) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = stringResource(R.string.advanced_options),
                        )
                    }
                    DropdownMenu(
                        expanded = menu_open.value,
                        onDismissRequest = { menu_open.value = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.advanced_options)) },
                            onClick = {
                                menu_open.value = false
                                advanced_open.value = true
                            },
                        )
                    }
                },
            )
        },
    ) { padding ->
        if (advanced_open.value) {
            AdvancedOptionsDialog(
                view_model = view_model,
                on_dismiss = { advanced_open.value = false },
            )
        }
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.smds_explainer))
            Text(
                text = "${stringResource(R.string.smds_server_label)}: $server",
                style = MaterialTheme.typography.bodyMedium,
            )
            Button(
                onClick = { view_model.discover() },
                enabled = state !is DiscoveryUiState.Searching,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.smds_check)) }

            when (val s = state) {
                is DiscoveryUiState.Idle -> Unit
                is DiscoveryUiState.Searching -> SearchingRow()
                is DiscoveryUiState.Failed ->
                    Text(stringResource(R.string.smds_failed, s.message))
                is DiscoveryUiState.Results ->
                    if (s.profiles.isEmpty()) {
                        Text(stringResource(R.string.smds_no_results))
                    } else {
                        Text(
                            stringResource(R.string.smds_results_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            items(s.profiles) { profile ->
                                DiscoveredProfileRow(profile) { on_download(profile) }
                            }
                        }
                    }
            }
        }
    }
}

// Advanced options: override the SM-DS server and optionally trust the
// GSMA test CI. Both are testing/edge-case affordances (see the screen
// docstring). Enabling the test CA shows a confirmation warning first,
// since it lets test RSP servers present a valid-looking chain.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AdvancedOptionsDialog(
    view_model: DownloadViewModel,
    on_dismiss: () -> Unit,
) {
    val smds_text = remember { mutableStateOf(view_model.smds_address()) }
    val smds_error = remember { mutableStateOf<String?>(null) }
    val test_ca = remember { mutableStateOf(view_model.test_ca_enabled()) }
    val confirm_test_ca = remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = on_dismiss,
        title = { Text(stringResource(R.string.advanced_options)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(
                    stringResource(R.string.advanced_smds_label),
                    style = MaterialTheme.typography.titleSmall,
                )
                OutlinedTextField(
                    value = smds_text.value,
                    onValueChange = {
                        smds_text.value = it
                        smds_error.value = null
                    },
                    singleLine = true,
                    isError = smds_error.value != null,
                    supportingText = {
                        Text(
                            smds_error.value
                                ?: stringResource(R.string.advanced_smds_hint),
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            stringResource(R.string.advanced_test_ca_label),
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Text(
                            stringResource(R.string.advanced_test_ca_summary),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    Switch(
                        checked = test_ca.value,
                        onCheckedChange = { want_on ->
                            if (want_on) {
                                // Require explicit confirmation before trusting
                                // the test CI.
                                confirm_test_ca.value = true
                            } else {
                                test_ca.value = false
                                view_model.set_test_ca_enabled(false)
                            }
                        },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                // Persist the SM-DS address; validate first.
                val result = runCatching { view_model.set_smds_address(smds_text.value) }
                if (result.isFailure) {
                    smds_error.value = result.exceptionOrNull()?.message
                        ?: "Invalid SM-DS address"
                } else {
                    on_dismiss()
                }
            }) { Text(stringResource(R.string.advanced_save)) }
        },
        dismissButton = {
            TextButton(onClick = on_dismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )

    if (confirm_test_ca.value) {
        AlertDialog(
            onDismissRequest = { confirm_test_ca.value = false },
            title = { Text(stringResource(R.string.advanced_test_ca_warning_title)) },
            text = { Text(stringResource(R.string.advanced_test_ca_warning_body)) },
            confirmButton = {
                TextButton(onClick = {
                    confirm_test_ca.value = false
                    test_ca.value = true
                    view_model.set_test_ca_enabled(true)
                }) { Text(stringResource(R.string.advanced_test_ca_warning_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { confirm_test_ca.value = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun SearchingRow() {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CircularProgressIndicator()
        Text(stringResource(R.string.smds_searching))
    }
}

@Composable
private fun DiscoveredProfileRow(
    profile: DiscoveredProfile,
    on_download: () -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val title = profile.metadata?.service_provider_name
                ?: profile.metadata?.profile_name
                ?: profile.smdp_fqdn
            Text(title, style = MaterialTheme.typography.titleMedium)
            profile.metadata?.iccid?.let { iccid ->
                Text(iccid, style = MaterialTheme.typography.bodySmall)
            }
            OutlinedButton(onClick = on_download, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.smds_download))
            }
        }
    }
}
