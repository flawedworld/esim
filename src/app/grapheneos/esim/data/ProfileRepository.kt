package app.grapheneos.esim.data

import android.content.Context
import android.service.euicc.EuiccProfileInfo
import android.util.Log
import app.grapheneos.esim.card.Es10Client
import app.grapheneos.esim.card.ProfileSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// Single source of truth for the UI's profile list. Reads the profile
// list over OMAPI (Es10Client) directly from the eUICC's ISD-R.

class ProfileRepository(private val context: Context) {

    private val es10 by lazy { Es10Client(context) }
    private val refresh_lock = Mutex()

    private val _profiles = MutableStateFlow<List<ProfileEntry>>(emptyList())
    val profiles: StateFlow<List<ProfileEntry>> = _profiles.asStateFlow()

    private val _state = MutableStateFlow<LoadState>(LoadState.Idle)
    val state: StateFlow<LoadState> = _state.asStateFlow()

    suspend fun refresh() = refresh_lock.withLock {
        _state.value = LoadState.Loading
        // Profiles are read over OMAPI from the ISD-R of an eUICC; profile
        // MANAGEMENT (enable/disable/rename/delete) goes through
        // EuiccCardManager, which selects the eUICC by card_id. Resolve
        // that card_id here so each entry carries a usable identifier
        // (an empty card_id makes every management op fail).
        val slot = EuiccSlotEnumerator.list(context).firstOrNull()
        val collected = try {
            es10.get_all_profiles().map { it.to_entry(slot) }
        } catch (e: Exception) {
            Log.w(TAG, "ES10 GetProfilesInfo failed", e)
            emptyList()
        }
        _profiles.value = collected
        _state.value = LoadState.Loaded
    }

    private fun ProfileSummary.to_entry(slot: EuiccSlot?): ProfileEntry = ProfileEntry(
        iccid = iccid,
        slot_id = slot?.slot_index ?: 0,
        card_id_string = slot?.card_id_string.orEmpty(),
        display_name = display_name,
        provider = service_provider_name,
        state = state,
    )

    private companion object { const val TAG = "eSIM/ProfileRepository" }
}

data class ProfileEntry(
    val iccid: String,
    val slot_id: Int,
    val card_id_string: String,
    val display_name: String,
    val provider: String?,
    val state: Int,
) {
    val is_enabled: Boolean
        get() = state == EuiccProfileInfo.PROFILE_STATE_ENABLED
}

sealed class LoadState {
    data object Idle : LoadState()
    data object Loading : LoadState()
    data object Loaded : LoadState()
}
