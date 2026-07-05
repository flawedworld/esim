package app.grapheneos.esim.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.grapheneos.esim.R
import app.grapheneos.esim.ui.theme.EsimTheme

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddProfileScreen(
    on_back: () -> Unit,
    on_scan_qr: () -> Unit,
    on_manual_entry: () -> Unit,
    on_smds_lookup: () -> Unit,
    // Null when the host has no carrier-entitlement flow (e.g. the
    // provisioning activity); the card is then hidden rather than shown
    // as an inert no-op.
    on_carrier_setup: (() -> Unit)? = null,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.add_profile_title)) },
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
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OptionCard(
                title = stringResource(R.string.add_profile_qr),
                subtitle = stringResource(R.string.add_profile_qr_subtitle),
                onClick = on_scan_qr,
            )
            OptionCard(
                title = stringResource(R.string.add_profile_manual),
                subtitle = stringResource(R.string.add_profile_manual_subtitle),
                onClick = on_manual_entry,
            )
            OptionCard(
                title = stringResource(R.string.add_profile_smds),
                subtitle = stringResource(R.string.add_profile_smds_subtitle),
                onClick = on_smds_lookup,
            )
            if (on_carrier_setup != null) OptionCard(
                title = stringResource(R.string.add_profile_carrier),
                subtitle = stringResource(R.string.add_profile_carrier_subtitle),
                onClick = on_carrier_setup,
            )
        }
    }
}

@Composable
private fun OptionCard(
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.elevatedCardColors(),
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun PreviewAddProfile() {
    EsimTheme {
        AddProfileScreen(on_back = {}, on_scan_qr = {}, on_manual_entry = {}, on_smds_lookup = {})
    }
}
