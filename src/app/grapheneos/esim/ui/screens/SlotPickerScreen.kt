package app.grapheneos.esim.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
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
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.grapheneos.esim.R
import app.grapheneos.esim.data.EuiccSlot
import app.grapheneos.esim.ui.theme.EsimTheme

// Shown only on devices with more than one eUICC. Lets the user choose
// which eUICC the new profile should be installed on. Single-eUICC
// devices skip straight to the download screen.

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SlotPickerScreen(
    slots: List<EuiccSlot>,
    on_back: () -> Unit,
    on_slot_chosen: (EuiccSlot) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.slot_picker_title)) },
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
                stringResource(R.string.slot_picker_help),
                style = MaterialTheme.typography.bodyMedium,
            )
            slots.forEach { slot ->
                SlotCard(slot, onClick = { on_slot_chosen(slot) })
            }
        }
    }
}

@Composable
private fun SlotCard(slot: EuiccSlot, onClick: () -> Unit) {
    // The EID is a stable hardware identifier, so it stays hidden by
    // default and the user reveals it with an explicit toggle rather than
    // it always being on screen. State is per-card and resets when the
    // screen is left.
    val eid_shown = remember { mutableStateOf(false) }
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.elevatedCardColors(),
    ) {
        Column(
            Modifier.padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val type_label = when (slot) {
                is EuiccSlot.Internal -> stringResource(R.string.slot_picker_internal)
                is EuiccSlot.Removable -> stringResource(R.string.slot_picker_removable)
            }
            Text(type_label, style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.slot_picker_slot_label, slot.slot_index),
                style = MaterialTheme.typography.bodyMedium,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    if (eid_shown.value) {
                        stringResource(R.string.slot_picker_eid, slot.card_id_string)
                    } else {
                        stringResource(R.string.slot_picker_eid_hidden)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                // Its own clickable so tapping it toggles visibility rather
                // than selecting the slot (the card's onClick).
                TextButton(onClick = { eid_shown.value = !eid_shown.value }) {
                    Text(
                        stringResource(
                            if (eid_shown.value) R.string.slot_picker_eid_hide
                            else R.string.slot_picker_eid_show,
                        ),
                    )
                }
            }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun PreviewSlotPicker() {
    EsimTheme {
        SlotPickerScreen(
            slots = listOf(
                EuiccSlot.Internal(card_id = 0, card_id_string = "8900...0", slot_index = 0),
                EuiccSlot.Removable(card_id = 1, card_id_string = "8900...1", slot_index = 1),
            ),
            on_back = {},
            on_slot_chosen = {},
        )
    }
}
