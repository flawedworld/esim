package app.grapheneos.esim.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.grapheneos.esim.R
import app.grapheneos.esim.ui.CarrierEntitlementUiState
import app.grapheneos.esim.ui.DownloadViewModel

// TS.43 carrier-entitlement entry (§13.3). User-initiated only: entering a
// server and tapping Continue is what triggers the EAP-AKA authentication
// to the carrier. The download/portal that follows is driven by the
// ViewModel's entitlement state (observed in MainActivity).

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CarrierEntitlementScreen(
    view_model: DownloadViewModel,
    on_back: () -> Unit,
) {
    val state by view_model.entitlement.collectAsState()
    val server = remember { mutableStateOf("") }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.carrier_entitlement_title)) },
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
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.carrier_entitlement_help))
            OutlinedTextField(
                value = server.value,
                onValueChange = { server.value = it.trim() },
                label = { Text(stringResource(R.string.carrier_entitlement_server_label)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Button(
                onClick = { view_model.start_carrier_entitlement(server.value) },
                enabled = server.value.isNotEmpty() && state !is CarrierEntitlementUiState.Working,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.carrier_entitlement_continue)) }

            when (val s = state) {
                is CarrierEntitlementUiState.Working -> Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.carrier_entitlement_working))
                }
                is CarrierEntitlementUiState.Done ->
                    Text(stringResource(R.string.carrier_entitlement_done))
                is CarrierEntitlementUiState.Failed ->
                    Text(
                        stringResource(R.string.carrier_entitlement_failed, s.message),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                // OpenPortal / StartDownload are handled by MainActivity's
                // observer (launches the portal or the download flow).
                else -> Unit
            }
        }
    }
}
