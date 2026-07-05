package app.grapheneos.esim.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.grapheneos.esim.R
import app.grapheneos.esim.ui.DownloadUiState
import app.grapheneos.esim.ui.DownloadViewModel
import app.grapheneos.esim.ui.theme.EsimTheme

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadScreen(
    view_model: DownloadViewModel,
    activation_code_text: String,
    switch_after_download: Boolean,
    slot_index: Int?,
    on_done: () -> Unit,
    on_cancel: () -> Unit,
) {
    val state by view_model.state.collectAsState()

    LaunchedEffect(activation_code_text, slot_index) {
        if (state is DownloadUiState.Idle) {
            val slot = slot_index?.let { idx ->
                view_model.list_slots().firstOrNull { it.slot_index == idx }
            }
            view_model.start(activation_code_text, switch_after_download, slot)
        }
    }

    androidx.activity.compose.BackHandler(enabled = state !is DownloadUiState.Done) {
        // Cancel the in-flight download on a back press; the on_cancel
        // callback owns the navigation pop so the back-stack stays
        // consistent with the rest of the graph.
        view_model.cancel()
        on_cancel()
    }

    DownloadContent(
        state = state,
        on_cancel = on_cancel,
        on_done = on_done,
        on_confirm_code = { view_model.submit_confirmation_code(it) },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DownloadContent(
    state: DownloadUiState,
    on_cancel: () -> Unit,
    on_done: () -> Unit,
    on_confirm_code: (String) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.download_progress_title)) })
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            when (state) {
                DownloadUiState.Idle,
                DownloadUiState.Connecting -> ProgressBlock(
                    stringResource(R.string.download_progress_step_init),
                    on_cancel,
                )
                DownloadUiState.Authenticating -> ProgressBlock(
                    stringResource(R.string.download_progress_step_auth),
                    on_cancel,
                )
                DownloadUiState.DownloadingPackage -> ProgressBlock(
                    stringResource(R.string.download_progress_step_download),
                    on_cancel,
                )
                DownloadUiState.Installing -> ProgressBlock(
                    stringResource(R.string.download_progress_step_install),
                    on_cancel,
                )
                is DownloadUiState.ConfirmationCodeNeeded -> ConfirmationCodeBlock(
                    profile_name = state.profile_name,
                    provider_name = state.provider_name,
                    on_confirm = on_confirm_code,
                    on_cancel = on_cancel,
                )
                is DownloadUiState.Done -> DoneBlock(state.iccid, on_done)
                is DownloadUiState.Failed -> FailedBlock(state.message, on_cancel)
            }
        }
    }
}

@Composable
private fun ProgressBlock(message: String, on_cancel: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        CircularProgressIndicator()
        Text(message)
        OutlinedButton(onClick = on_cancel) {
            Text(stringResource(R.string.download_cancel))
        }
    }
}

@Composable
private fun ConfirmationCodeBlock(
    profile_name: String?,
    provider_name: String?,
    on_confirm: (String) -> Unit,
    on_cancel: () -> Unit,
) {
    val code = remember { mutableStateOf("") }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.confirmation_code_title),
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(stringResource(R.string.confirmation_code_help))
        if (provider_name != null || profile_name != null) {
            Text(
                listOfNotNull(provider_name, profile_name).joinToString(" — "),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        OutlinedTextField(
            value = code.value,
            onValueChange = { input -> code.value = input.filter(Char::isDigit) },
            label = { Text(stringResource(R.string.confirmation_code_label)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.padding(4.dp))
        Button(
            onClick = { on_confirm(code.value) },
            enabled = code.value.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.confirmation_code_confirm)) }
        OutlinedButton(
            onClick = on_cancel,
            modifier = Modifier.fillMaxWidth(),
        ) { Text(stringResource(R.string.cancel)) }
    }
}

@Composable
private fun DoneBlock(iccid: String?, on_done: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.download_complete),
            style = MaterialTheme.typography.headlineSmall,
        )
        if (iccid != null) {
            Text(
                stringResource(R.string.download_complete_iccid, iccid),
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Button(onClick = on_done) { Text(stringResource(R.string.ok)) }
    }
}

@Composable
private fun FailedBlock(message: String, on_dismiss: () -> Unit) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(
            stringResource(R.string.download_failed_title),
            style = MaterialTheme.typography.headlineSmall,
        )
        Text(message, style = MaterialTheme.typography.bodyMedium)
        Button(onClick = on_dismiss) { Text(stringResource(R.string.ok)) }
    }
}

@Preview(showBackground = true)
@Composable
private fun PreviewDownloadAuthenticating() {
    EsimTheme {
        DownloadContent(
            state = DownloadUiState.Authenticating,
            on_cancel = {},
            on_done = {},
            on_confirm_code = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun PreviewDownloadConfirmationCode() {
    EsimTheme {
        DownloadContent(
            state = DownloadUiState.ConfirmationCodeNeeded(
                transaction_id = "abcdef",
                profile_name = "Mint Mobile",
                provider_name = "Mint",
            ),
            on_cancel = {},
            on_done = {},
            on_confirm_code = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun PreviewDownloadDone() {
    EsimTheme {
        DownloadContent(
            state = DownloadUiState.Done(iccid = "8900000000000001234"),
            on_cancel = {},
            on_done = {},
            on_confirm_code = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun PreviewDownloadFailed() {
    EsimTheme {
        DownloadContent(
            state = DownloadUiState.Failed("Carrier server unavailable"),
            on_cancel = {},
            on_done = {},
            on_confirm_code = {},
        )
    }
}
