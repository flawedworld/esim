package app.grapheneos.esim.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import app.grapheneos.esim.R
import app.grapheneos.esim.data.LoadState
import app.grapheneos.esim.data.ProfileEntry
import app.grapheneos.esim.data.ProfileRepository
import app.grapheneos.esim.ui.theme.EsimTheme

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileListScreen(
    repository: ProfileRepository,
    on_add_profile: () -> Unit,
    on_select_profile: (ProfileEntry) -> Unit,
) {
    val profiles by repository.profiles.collectAsState()
    val state by repository.state.collectAsState()

    LaunchedEffect(Unit) { repository.refresh() }

    ProfileListContent(
        profiles = profiles,
        load_state = state,
        on_add_profile = on_add_profile,
        on_select_profile = on_select_profile,
    )
}

// State-only composable: takes the data directly so previews and tests
// can render the screen without a live ProfileRepository.
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfileListContent(
    profiles: List<ProfileEntry>,
    load_state: LoadState,
    on_add_profile: () -> Unit,
    on_select_profile: (ProfileEntry) -> Unit,
) {
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.profile_list_title)) })
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = on_add_profile,
                text = { Text(stringResource(R.string.profile_list_add)) },
                // No leading icon — keeps the icon dependency surface minimal.
                icon = {},
            )
        },
    ) { padding ->
        when {
            load_state == LoadState.Loading && profiles.isEmpty() ->
                LoadingState(Modifier.padding(padding))
            profiles.isEmpty() ->
                EmptyState(Modifier.padding(padding), on_add_profile)
            else -> ProfileList(
                modifier = Modifier.padding(padding),
                profiles = profiles,
                on_select_profile = on_select_profile,
            )
        }
    }
}

@Composable
private fun LoadingState(modifier: Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            CircularProgressIndicator()
            Text(
                stringResource(R.string.loading_profiles),
                modifier = Modifier.padding(top = 16.dp),
            )
        }
    }
}

@Composable
private fun EmptyState(modifier: Modifier, on_add_profile: () -> Unit) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                stringResource(R.string.empty_no_profiles),
                style = MaterialTheme.typography.titleMedium,
            )
            ExtendedFloatingActionButton(
                onClick = on_add_profile,
                text = { Text(stringResource(R.string.empty_action_add)) },
                icon = {},
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfileList(
    modifier: Modifier,
    profiles: List<ProfileEntry>,
    on_select_profile: (ProfileEntry) -> Unit,
) {
    LazyColumn(modifier.fillMaxSize()) {
        items(profiles, key = { it.iccid }) { profile ->
            ProfileRow(profile, on_click = { on_select_profile(profile) })
            HorizontalDivider()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProfileRow(profile: ProfileEntry, on_click: () -> Unit) {
    ListItem(
        headlineContent = { Text(profile.display_name) },
        supportingContent = {
            val provider = profile.provider
                ?.takeIf { it.isNotBlank() && it != profile.display_name }
            val text = provider ?: profile.iccid
            Text(text, style = MaterialTheme.typography.bodySmall)
        },
        trailingContent = {
            val label = if (profile.is_enabled) {
                stringResource(R.string.profile_state_enabled)
            } else {
                stringResource(R.string.profile_state_disabled)
            }
            AssistChip(
                onClick = on_click,
                label = { Text(label) },
                colors = AssistChipDefaults.assistChipColors(),
            )
        },
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp),
    )
}

private fun preview_entry(
    iccid: String,
    name: String,
    provider: String?,
    enabled: Boolean,
) = ProfileEntry(
    iccid = iccid,
    slot_id = 0,
    card_id_string = "8900...",
    display_name = name,
    provider = provider,
    state = if (enabled) {
        android.service.euicc.EuiccProfileInfo.PROFILE_STATE_ENABLED
    } else {
        android.service.euicc.EuiccProfileInfo.PROFILE_STATE_DISABLED
    },
)

@Preview(showBackground = true)
@Composable
private fun PreviewProfileListEmpty() {
    EsimTheme {
        ProfileListContent(
            profiles = emptyList(),
            load_state = LoadState.Loaded,
            on_add_profile = {},
            on_select_profile = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun PreviewProfileListLoading() {
    EsimTheme {
        ProfileListContent(
            profiles = emptyList(),
            load_state = LoadState.Loading,
            on_add_profile = {},
            on_select_profile = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun PreviewProfileListPopulated() {
    EsimTheme {
        ProfileListContent(
            profiles = listOf(
                preview_entry("89000000000000001234", "Mint Mobile", "Mint Mobile", enabled = true),
                preview_entry("89000000000000005678", "T-Mobile work", "T-Mobile", enabled = false),
            ),
            load_state = LoadState.Loaded,
            on_add_profile = {},
            on_select_profile = {},
        )
    }
}
