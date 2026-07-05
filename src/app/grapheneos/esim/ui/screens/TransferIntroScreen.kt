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

// Entry screen for ACTION_TRANSFER_EMBEDDED_SUBSCRIPTIONS. An eSIM
// profile is bound to one eUICC and cannot be copied device-to-device
// over the open EuiccService contract, so a "transfer" is really the
// carrier re-issuing the profile to this device. This screen surfaces
// the two ways a re-issued profile reaches us: SM-DS discovery (the
// carrier left a pending download event keyed to this EID) or an
// activation code (QR / manual). All three route into the same download
// flow the add-profile path uses.

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransferIntroScreen(
    on_back: () -> Unit,
    on_smds_lookup: () -> Unit,
    on_scan_qr: () -> Unit,
    on_manual_entry: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.transfer_title)) },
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
            Text(
                stringResource(R.string.transfer_intro),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(bottom = 4.dp),
            )
            TransferOptionCard(
                title = stringResource(R.string.transfer_smds),
                subtitle = stringResource(R.string.transfer_smds_subtitle),
                onClick = on_smds_lookup,
            )
            TransferOptionCard(
                title = stringResource(R.string.transfer_qr),
                subtitle = stringResource(R.string.transfer_qr_subtitle),
                onClick = on_scan_qr,
            )
            TransferOptionCard(
                title = stringResource(R.string.transfer_manual),
                subtitle = stringResource(R.string.transfer_manual_subtitle),
                onClick = on_manual_entry,
            )
        }
    }
}

@Composable
private fun TransferOptionCard(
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
private fun PreviewTransferIntro() {
    EsimTheme {
        TransferIntroScreen(
            on_back = {},
            on_smds_lookup = {},
            on_scan_qr = {},
            on_manual_entry = {},
        )
    }
}
