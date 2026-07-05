package app.grapheneos.esim.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.grapheneos.esim.R
import app.grapheneos.esim.rsp.ActivationCode
import app.grapheneos.esim.ui.theme.EsimTheme

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ManualEntryScreen(
    initial_value: String?,
    on_back: () -> Unit,
    on_continue: (activation_code_text: String) -> Unit,
) {
    val text = remember { mutableStateOf(initial_value.orEmpty()) }
    val error = remember { mutableStateOf<String?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.manual_entry_title)) },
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
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            OutlinedTextField(
                value = text.value,
                onValueChange = {
                    text.value = it
                    error.value = null
                },
                label = { Text(stringResource(R.string.manual_entry_label)) },
                placeholder = { Text(stringResource(R.string.manual_entry_hint)) },
                singleLine = false,
                minLines = 2,
                isError = error.value != null,
                supportingText = error.value?.let { msg -> { Text(msg) } },
                modifier = Modifier.fillMaxWidth(),
            )
            val invalid_msg = stringResource(R.string.manual_entry_invalid)
            Button(
                onClick = {
                    val trimmed = text.value.trim()
                    val parsed = runCatching { ActivationCode.parse(trimmed) }.getOrNull()
                    if (parsed == null) {
                        error.value = invalid_msg
                    } else {
                        on_continue(trimmed)
                    }
                },
                enabled = text.value.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.manual_entry_continue)) }
        }
    }
}

@Preview(showBackground = true)
@Composable
private fun PreviewManualEntry() {
    EsimTheme {
        ManualEntryScreen(initial_value = null, on_back = {}, on_continue = {})
    }
}

@Preview(showBackground = true)
@Composable
private fun PreviewManualEntryPrefilled() {
    EsimTheme {
        ManualEntryScreen(
            initial_value = "LPA:1\$smdp.example.com\$ABC-123",
            on_back = {},
            on_continue = {},
        )
    }
}
