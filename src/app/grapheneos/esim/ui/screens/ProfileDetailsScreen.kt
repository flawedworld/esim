package app.grapheneos.esim.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.grapheneos.esim.R
import app.grapheneos.esim.card.EuiccCardClient
import app.grapheneos.esim.data.ProfileEntry
import app.grapheneos.esim.data.ProfileRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileDetailsScreen(
    iccid: String,
    repository: ProfileRepository,
    card_client: EuiccCardClient,
    on_back: () -> Unit,
) {
    val profiles by repository.profiles.collectAsState()
    val profile = profiles.firstOrNull { it.iccid == iccid }
    val scope = rememberCoroutineScope()
    val snackbar_host_state = remember { SnackbarHostState() }

    val show_delete_dialog = remember { mutableStateOf(false) }
    val show_rename_dialog = remember { mutableStateOf(false) }
    val is_busy = remember { mutableStateOf(false) }

    // Back press priority: dialogs first, then leave the screen.
    BackHandler(enabled = show_delete_dialog.value) { show_delete_dialog.value = false }
    BackHandler(enabled = show_rename_dialog.value && !show_delete_dialog.value) { show_rename_dialog.value = false }

    val msg_enabled = stringResource(R.string.snackbar_profile_enabled)
    val msg_disabled = stringResource(R.string.snackbar_profile_disabled)
    val msg_renamed = stringResource(R.string.snackbar_profile_renamed)
    val msg_deleted = stringResource(R.string.snackbar_profile_deleted)
    val msg_failed = stringResource(R.string.snackbar_profile_action_failed)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.profile_details_title)) },
                navigationIcon = {
                    IconButton(onClick = on_back) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.content_desc_back),
                        )
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar_host_state) },
    ) { padding ->
        if (profile == null) {
            Text(
                stringResource(R.string.profile_not_found),
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
            )
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            if (is_busy.value) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(profile.display_name, style = MaterialTheme.typography.headlineSmall)
                DetailRow(stringResource(R.string.profile_details_iccid), profile.iccid)
                profile.provider?.let {
                    DetailRow(stringResource(R.string.profile_details_provider), it)
                }
                DetailRow(
                    stringResource(R.string.profile_details_state),
                    if (profile.is_enabled) stringResource(R.string.profile_state_enabled)
                    else stringResource(R.string.profile_state_disabled),
                )
                DetailRow(stringResource(R.string.profile_details_slot), profile.slot_id.toString())

                HorizontalDivider(Modifier.padding(vertical = 8.dp))

                if (profile.is_enabled) {
                    Button(
                        onClick = {
                            run_busy(scope, { is_busy.value = it }) {
                                runCatching {
                                    card_client.disable_profile(
                                        profile.card_id_string, profile.iccid, refresh = true,
                                    )
                                    repository.refresh()
                                }.fold(
                                    onSuccess = { snackbar_host_state.showSnackbar(msg_disabled) },
                                    onFailure = { snackbar_host_state.showSnackbar(msg_failed) },
                                )
                            }
                        },
                        enabled = !is_busy.value,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.profile_action_disable)) }
                } else {
                    Button(
                        onClick = {
                            run_busy(scope, { is_busy.value = it }) {
                                runCatching {
                                    card_client.switch_to_profile(
                                        profile.card_id_string, profile.iccid, refresh = true,
                                    )
                                    repository.refresh()
                                }.fold(
                                    onSuccess = { snackbar_host_state.showSnackbar(msg_enabled) },
                                    onFailure = { snackbar_host_state.showSnackbar(msg_failed) },
                                )
                            }
                        },
                        enabled = !is_busy.value,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text(stringResource(R.string.profile_action_enable)) }
                }
                OutlinedButton(
                    onClick = { show_rename_dialog.value = true },
                    enabled = !is_busy.value,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.profile_action_rename)) }
                OutlinedButton(
                    onClick = { show_delete_dialog.value = true },
                    enabled = !is_busy.value,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.profile_action_delete)) }
            }
        }
    }

    if (show_delete_dialog.value) profile?.let { p ->
        DeleteDialog(
            on_dismiss = { show_delete_dialog.value = false },
            on_confirm = {
                show_delete_dialog.value = false
                run_busy(scope, { is_busy.value = it }) {
                    runCatching {
                        if (p.is_enabled) {
                            card_client.disable_profile(
                                p.card_id_string, p.iccid, refresh = false,
                            )
                        }
                        card_client.delete_profile(p.card_id_string, p.iccid)
                        repository.refresh()
                    }.fold(
                        onSuccess = {
                            snackbar_host_state.showSnackbar(msg_deleted)
                            on_back()
                        },
                        onFailure = { snackbar_host_state.showSnackbar(msg_failed) },
                    )
                }
            },
        )
    }

    if (show_rename_dialog.value) profile?.let { p ->
        RenameDialog(
            initial = p.display_name,
            on_dismiss = { show_rename_dialog.value = false },
            on_save = { new_name ->
                show_rename_dialog.value = false
                run_busy(scope, { is_busy.value = it }) {
                    runCatching {
                        card_client.set_nickname(
                            p.card_id_string, p.iccid, new_name,
                        )
                        repository.refresh()
                    }.fold(
                        onSuccess = { snackbar_host_state.showSnackbar(msg_renamed) },
                        onFailure = { snackbar_host_state.showSnackbar(msg_failed) },
                    )
                }
            },
        )
    }
}

private fun run_busy(
    scope: CoroutineScope,
    set_busy: (Boolean) -> Unit,
    block: suspend () -> Unit,
) {
    scope.launch {
        set_busy(true)
        try { block() } finally { set_busy(false) }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelSmall)
        Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun DeleteDialog(on_dismiss: () -> Unit, on_confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = on_dismiss,
        title = { Text(stringResource(R.string.profile_delete_confirm_title)) },
        text = { Text(stringResource(R.string.profile_delete_confirm_body)) },
        confirmButton = {
            TextButton(onClick = on_confirm) {
                Text(stringResource(R.string.profile_delete_confirm_yes))
            }
        },
        dismissButton = {
            TextButton(onClick = on_dismiss) {
                Text(stringResource(R.string.profile_delete_confirm_no))
            }
        },
    )
}

@Composable
private fun RenameDialog(
    initial: String,
    on_dismiss: () -> Unit,
    on_save: (String) -> Unit,
) {
    val text = remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = on_dismiss,
        title = { Text(stringResource(R.string.profile_rename_title)) },
        text = {
            OutlinedTextField(
                value = text.value,
                onValueChange = { text.value = it },
                label = { Text(stringResource(R.string.profile_rename_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
        },
        confirmButton = {
            TextButton(
                onClick = { on_save(text.value.trim().takeIf { it.isNotEmpty() } ?: initial) },
            ) { Text(stringResource(R.string.profile_rename_save)) }
        },
        dismissButton = {
            TextButton(onClick = on_dismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
