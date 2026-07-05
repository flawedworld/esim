package app.grapheneos.esim.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.service.euicc.EuiccService
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import app.grapheneos.esim.R
import app.grapheneos.esim.ui.theme.EsimTheme

// Receives the framework's resolution intents:
//   ACTION_RESOLVE_RESOLVABLE_ERRORS — the Q+ download-time resolution
//      action. EXTRA_RESOLVABLE_ERRORS carries a bitmap of the errors to
//      resolve (RESOLVABLE_ERROR_CONFIRMATION_CODE / _POLICY_RULES); we
//      collect a confirmation code and/or a policy-rules consent and
//      return them in the result bundle.
//   ACTION_RESOLVE_CONFIRMATION_CODE — pre-Q deprecated single-error
//      form; show numeric prompt; return EXTRA_RESOLUTION_CONFIRMATION_CODE.
//   ACTION_RESOLVE_DEACTIVATE_SIM   — confirm-and-deactivate prompt.
//   ACTION_RESOLVE_NO_PRIVILEGES    — informational; no input collected.
//
// When this activity finishes with RESULT_OK, the framework re-invokes
// the corresponding EuiccService callback with the result bundle as
// resolved_bundle.

class ResolutionActivity : ComponentActivity() {

    override fun onCreate(saved_instance_state: Bundle?) {
        super.onCreate(saved_instance_state)
        enableEdgeToEdge()
        val action = intent?.action.orEmpty()
        setContent {
            EsimTheme {
                when (action) {
                    EuiccService.ACTION_RESOLVE_RESOLVABLE_ERRORS ->
                        ResolvableErrorsPrompt()
                    EuiccService.ACTION_RESOLVE_CONFIRMATION_CODE ->
                        ConfirmationCodePrompt(
                            { code -> finish_with(code = code) },
                            ::cancel,
                        )
                    EuiccService.ACTION_RESOLVE_DEACTIVATE_SIM ->
                        DeactivateSimPrompt(
                            { allow -> finish_with(allow_policy_rules = allow) },
                            ::cancel,
                        )
                    EuiccService.ACTION_RESOLVE_NO_PRIVILEGES ->
                        NoPrivilegesNotice(::cancel)
                    else -> NoPrivilegesNotice(::cancel)
                }
            }
        }
    }

    // Dispatch for ACTION_RESOLVE_RESOLVABLE_ERRORS based on the error
    // bitmap. If a confirmation code is required we prompt for it; the
    // policy-rules error is a consent to apply the profile's policy rules
    // (e.g. disabling/replacing an existing profile), surfaced via the
    // same deactivate/consent prompt.
    @Composable
    private fun ResolvableErrorsPrompt() {
        val errors = intent.getIntExtra(EuiccService.EXTRA_RESOLVABLE_ERRORS, 0)
        val need_cc = errors and EuiccService.RESOLVABLE_ERROR_CONFIRMATION_CODE != 0
        val need_policy = errors and EuiccService.RESOLVABLE_ERROR_POLICY_RULES != 0
        when {
            need_cc -> ConfirmationCodePrompt(
                { code -> finish_with(code = code, allow_policy_rules = need_policy) },
                ::cancel,
            )
            need_policy -> DeactivateSimPrompt(
                { allow -> finish_with(allow_policy_rules = allow) },
                ::cancel,
            )
            // No known bit set — nothing to collect; consent to proceed.
            else -> NoPrivilegesNotice { finish_with() }
        }
    }

    // Build the resolution result bundle. Only the extras corresponding to
    // the errors actually resolved are set.
    private fun finish_with(code: String? = null, allow_policy_rules: Boolean? = null) {
        val data = Intent().apply {
            code?.let { putExtra(EuiccService.EXTRA_RESOLUTION_CONFIRMATION_CODE, it) }
            allow_policy_rules?.let {
                putExtra(EuiccService.EXTRA_RESOLUTION_ALLOW_POLICY_RULES, it)
            }
        }
        setResult(Activity.RESULT_OK, data)
        finish()
    }

    private fun cancel() {
        setResult(Activity.RESULT_CANCELED)
        finish()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConfirmationCodePrompt(
    on_confirm: (String) -> Unit,
    on_cancel: () -> Unit,
) {
    // Explicit MutableState (not a `by` delegate): the kotlinc JVM back-end
    // in this tree fails to inline a delegated MutableState captured across
    // the Scaffold content's nested inline lambda ("Couldn't inline method
    // call: remember"). Using code.value sidesteps that codegen path.
    val code = remember { mutableStateOf("") }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.confirmation_code_title)) })
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.confirmation_code_help))
            OutlinedTextField(
                value = code.value,
                onValueChange = { input -> code.value = input.filter { ch -> ch.isDigit() } },
                label = { Text(stringResource(R.string.confirmation_code_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.padding(8.dp))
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
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeactivateSimPrompt(
    on_choice: (Boolean) -> Unit,
    on_cancel: () -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.deactivate_sim_title)) })
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.deactivate_sim_body))
            Spacer(Modifier.padding(8.dp))
            Button(
                onClick = { on_choice(true) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.deactivate_sim_continue)) }
            OutlinedButton(
                onClick = on_cancel,
                modifier = Modifier.fillMaxWidth(),
            ) { Text(stringResource(R.string.cancel)) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun NoPrivilegesNotice(on_dismiss: () -> Unit) {
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.no_privileges_title)) })
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(stringResource(R.string.no_privileges_body))
            Spacer(Modifier.padding(8.dp))
            Button(onClick = on_dismiss, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.ok))
            }
        }
    }
}
