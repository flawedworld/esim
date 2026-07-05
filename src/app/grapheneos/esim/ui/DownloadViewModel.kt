package app.grapheneos.esim.ui

import android.content.Context
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.grapheneos.esim.App
import app.grapheneos.esim.card.EuiccCardClient
import app.grapheneos.esim.data.EuiccSlot
import app.grapheneos.esim.data.EuiccSlotEnumerator
import app.grapheneos.esim.rsp.ActivationCode
import app.grapheneos.esim.rsp.EsNineClient
import app.grapheneos.esim.rsp.EsNineException
import app.grapheneos.esim.rsp.EsNineStatusCode
import app.grapheneos.esim.service.ConfirmationCodeRequiredException
import app.grapheneos.esim.service.DiscoveredProfile
import app.grapheneos.esim.service.DownloadState
import app.grapheneos.esim.service.ProfileDownloadTransaction
import app.grapheneos.esim.service.SessionStore
import app.grapheneos.esim.service.Ts43Client
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

// Drives the in-app download flow (the user-initiated path; carrier-app
// initiated downloads still go through LpaEuiccService.onDownloadSubscription).
//
// State progression:
//   Idle → Connecting → Authenticating → DownloadingPackage →
//   Installing → Done(iccid)
// Off-path:
//   ConfirmationCodeNeeded(metadata) — waiting for the user to type a code
//   Failed(message)

class DownloadViewModel(application: android.app.Application) : AndroidViewModel(application) {

    private val app = application as App
    private val card_client: EuiccCardClient get() = app.card_client
    private val es9_client: EsNineClient get() = app.es9_client
    private val session_store by lazy { SessionStore(app) }

    private val _state = MutableStateFlow<DownloadUiState>(DownloadUiState.Idle)
    val state: StateFlow<DownloadUiState> = _state.asStateFlow()

    private var current_job: Job? = null
    private var pending_activation_code: ActivationCode? = null
    private var pending_switch_after: Boolean = true
    private var pending_slot: EuiccSlot? = null

    /** All eUICC slots discoverable on this device. Snapshot taken on demand. */
    fun list_slots(): List<EuiccSlot> = EuiccSlotEnumerator.list(app)

    fun start(
        activation_code_text: String,
        switch_after_download: Boolean,
        slot: EuiccSlot? = null,
    ) {
        val parsed = try {
            ActivationCode.parse(activation_code_text)
        } catch (e: IllegalArgumentException) {
            _state.value = DownloadUiState.Failed(e.message ?: "Invalid activation code")
            return
        }
        pending_activation_code = parsed
        pending_switch_after = switch_after_download
        pending_slot = slot
        run_download(parsed, confirmation_code = null)
    }

    fun submit_confirmation_code(code: String) {
        val ac = pending_activation_code ?: return
        run_download(ac, confirmation_code = code)
    }

    fun cancel() {
        current_job?.cancel()
        _state.value = DownloadUiState.Idle
    }

    // ---- SM-DS discovery ------------------------------------------------
    //
    // Privacy: discovery sends the eUICC's EID to the discovery server, so
    // it runs ONLY when the user explicitly triggers it here (or a
    // privileged caller invokes the framework callback). There is no
    // automatic/background polling.

    private val _discovery = MutableStateFlow<DiscoveryUiState>(DiscoveryUiState.Idle)
    val discovery: StateFlow<DiscoveryUiState> = _discovery.asStateFlow()

    private var discovery_job: Job? = null

    /** The discovery server that will be queried, for display in the UI. */
    fun smds_address(): String = app.settings.smds_address

    /** True if the SM-DS address is a user-set custom value (not the default). */
    fun smds_address_is_custom(): Boolean = app.settings.smds_address_is_custom

    /**
     * Set (or clear, if blank) the custom SM-DS address. Throws
     * IllegalArgumentException if non-blank and not a bare FQDN; the caller
     * surfaces that to the user. TLS to the custom server is still pinned to
     * the trusted CA set (production always; test only if enabled).
     */
    fun set_smds_address(value: String) {
        app.settings.smds_address = value
    }

    /** Whether the GSMA test CI is currently trusted (advanced option). */
    fun test_ca_enabled(): Boolean = app.settings.test_ca_enabled

    /**
     * Enable/disable additive test-CA trust and rebuild the ES9+ client so
     * the new trust set applies immediately (no restart). Production pinning
     * is unaffected either way.
     */
    fun set_test_ca_enabled(enabled: Boolean) {
        app.settings.test_ca_enabled = enabled
        app.rebuild_es9_client()
    }

    /** User pressed "look up profiles": query the configured SM-DS now. */
    fun discover(slot: EuiccSlot? = null) {
        discovery_job?.cancel()
        pending_slot = slot
        discovery_job = viewModelScope.launch {
            _discovery.value = DiscoveryUiState.Searching
            try {
                val target_slot = slot ?: EuiccSlotEnumerator.list(app).firstOrNull()
                if (target_slot == null) {
                    _discovery.value = DiscoveryUiState.Failed("No eUICC available")
                    return@launch
                }
                val txn = ProfileDownloadTransaction(
                    card_client = card_client,
                    es9_client = es9_client,
                    session_store = session_store,
                    card_id = target_slot.card_id_string,
                    slot_id = target_slot.slot_index,
                )
                val found = txn.discover(app.settings.smds_address)
                _discovery.value = DiscoveryUiState.Results(found)
            } catch (e: Exception) {
                Log.w(TAG, "SM-DS discovery failed", e)
                _discovery.value = DiscoveryUiState.Failed(error_message_for(e))
            }
        }
    }

    fun reset_discovery() {
        discovery_job?.cancel()
        _discovery.value = DiscoveryUiState.Idle
    }

    // ---- TS.43 carrier entitlement (§13.3) ------------------------------
    //
    // Privacy: this authenticates the SIM to the carrier's entitlement
    // server over EAP-AKA, so like discovery it runs ONLY on an explicit
    // user action. The carrier either hands back a profile to download, or
    // a websheet URL that the Activity opens in the isolated portal WebView.

    private val _entitlement = MutableStateFlow<CarrierEntitlementUiState>(
        CarrierEntitlementUiState.Idle,
    )
    val entitlement: StateFlow<CarrierEntitlementUiState> = _entitlement.asStateFlow()

    private var entitlement_job: Job? = null

    /**
     * Run the TS.43 ODSA flow against [entitlement_server] for the given
     * slot. On success emits either StartDownload (feed the normal flow)
     * or OpenPortal (Activity launches CarrierPortalActivity).
     */
    fun start_carrier_entitlement(entitlement_server: String, slot: EuiccSlot? = null) {
        entitlement_job?.cancel()
        pending_slot = slot
        entitlement_job = viewModelScope.launch {
            _entitlement.value = CarrierEntitlementUiState.Working
            try {
                val target_slot = slot ?: EuiccSlotEnumerator.list(app).firstOrNull()
                if (target_slot == null) {
                    _entitlement.value = CarrierEntitlementUiState.Failed("No eUICC available")
                    return@launch
                }
                val server_url = try {
                    java.net.URL(
                        if (entitlement_server.contains("://")) entitlement_server
                        else "https://$entitlement_server",
                    )
                } catch (e: Exception) {
                    _entitlement.value =
                        CarrierEntitlementUiState.Failed("Invalid entitlement server")
                    return@launch
                }
                val result = Ts43Client(app).manage_subscription(
                    entitlement_server = server_url,
                    slot_index = target_slot.slot_index,
                    eid = target_slot.card_id_string,
                )
                _entitlement.value = when (result) {
                    is Ts43Client.OdsaResult.Download -> {
                        val code = result.activation_code
                            ?: result.smdp_addresses.firstOrNull()?.let { "LPA:1\$$it\$" }
                        if (code == null) {
                            CarrierEntitlementUiState.Failed("Carrier returned no activation code")
                        } else {
                            CarrierEntitlementUiState.StartDownload(code)
                        }
                    }
                    is Ts43Client.OdsaResult.Websheet ->
                        CarrierEntitlementUiState.OpenPortal(result.url)
                    is Ts43Client.OdsaResult.Done -> CarrierEntitlementUiState.Done
                    is Ts43Client.OdsaResult.Failed ->
                        CarrierEntitlementUiState.Failed(result.message)
                }
            } catch (e: Exception) {
                Log.w(TAG, "carrier entitlement failed", e)
                _entitlement.value = CarrierEntitlementUiState.Failed(error_message_for(e))
            }
        }
    }

    fun reset_entitlement() {
        entitlement_job?.cancel()
        _entitlement.value = CarrierEntitlementUiState.Idle
    }

    private fun run_download(activation_code: ActivationCode, confirmation_code: String?) {
        current_job?.cancel()
        current_job = viewModelScope.launch {
            try {
                _state.value = DownloadUiState.Connecting
                val target_slot = pending_slot ?: EuiccSlotEnumerator.list(app).firstOrNull()
                if (target_slot == null) {
                    _state.value = DownloadUiState.Failed("No eUICC available")
                    return@launch
                }
                val txn = ProfileDownloadTransaction(
                    card_client = card_client,
                    es9_client = es9_client,
                    session_store = session_store,
                    card_id = target_slot.card_id_string,
                    slot_id = target_slot.slot_index,
                    progress_listener = { state ->
                        _state.value = when (state) {
                            DownloadState.INIT -> DownloadUiState.Connecting
                            DownloadState.INITIATED,
                            DownloadState.AUTHENTICATING -> DownloadUiState.Authenticating
                            DownloadState.AUTH_OK,
                            DownloadState.DOWNLOADING -> DownloadUiState.DownloadingPackage
                            DownloadState.INSTALLED -> DownloadUiState.Installing
                            DownloadState.NOTIFIED -> DownloadUiState.Installing
                        }
                    },
                )
                val result = txn.download(
                    activation_code = activation_code,
                    confirmation_code = confirmation_code,
                    switch_after_download = pending_switch_after,
                )
                _state.value = DownloadUiState.Done(result.iccid)
                app.profile_repository.refresh()
            } catch (e: ConfirmationCodeRequiredException) {
                _state.value = DownloadUiState.ConfirmationCodeNeeded(
                    transaction_id = e.transaction_id,
                    profile_name = e.metadata?.profile_name,
                    provider_name = e.metadata?.service_provider_name,
                )
            } catch (e: Exception) {
                Log.w(TAG, "Download failed", e)
                _state.value = DownloadUiState.Failed(error_message_for(e))
            }
        }
    }

    private fun error_message_for(e: Throwable): String {
        var cur: Throwable? = e
        while (cur != null) {
            if (cur is EsNineException) {
                val typed = cur.typed_code ?: return cur.message ?: "Carrier rejected request"
                return when (typed) {
                    is EsNineStatusCode.InvalidMatchingId ->
                        "Activation code is invalid or already used"
                    is EsNineStatusCode.MatchingIdAlreadyAssigned ->
                        "This activation code has already been used"
                    is EsNineStatusCode.EuiccNotEligible ->
                        "This device's eUICC is not eligible for this profile"
                    is EsNineStatusCode.DownloadRefused ->
                        "The carrier refused the download"
                    is EsNineStatusCode.ProfilePolicyMismatch ->
                        "Profile policy prevents this download right now"
                    is EsNineStatusCode.ConfirmationCodeMissing ->
                        "Confirmation code required"
                    is EsNineStatusCode.ConfirmationCodeInvalid ->
                        "Confirmation code is incorrect"
                    is EsNineStatusCode.ConfirmationCodeRetriesExceeded ->
                        "Too many incorrect confirmation codes — start over"
                    is EsNineStatusCode.AuthenticationFailed ->
                        "Authentication with the carrier failed"
                    is EsNineStatusCode.TransactionExpired ->
                        "The download session expired — please try again"
                    is EsNineStatusCode.SmdpUnavailable ->
                        "Carrier server unavailable"
                    is EsNineStatusCode.Unknown ->
                        "Carrier error: ${typed.subject_code}/${typed.reason_code}"
                }
            }
            cur = cur.cause
        }
        return e.message ?: "Download failed"
    }

    private companion object { const val TAG = "eSIM/DownloadVM" }
}

sealed class DownloadUiState {
    data object Idle : DownloadUiState()
    data object Connecting : DownloadUiState()
    data object Authenticating : DownloadUiState()
    data object DownloadingPackage : DownloadUiState()
    data object Installing : DownloadUiState()
    data class ConfirmationCodeNeeded(
        val transaction_id: String,
        val profile_name: String?,
        val provider_name: String?,
    ) : DownloadUiState()
    data class Done(val iccid: String?) : DownloadUiState()
    data class Failed(val message: String) : DownloadUiState()
}

sealed class DiscoveryUiState {
    data object Idle : DiscoveryUiState()
    data object Searching : DiscoveryUiState()
    data class Results(val profiles: List<DiscoveredProfile>) : DiscoveryUiState()
    data class Failed(val message: String) : DiscoveryUiState()
}

sealed class CarrierEntitlementUiState {
    data object Idle : CarrierEntitlementUiState()
    data object Working : CarrierEntitlementUiState()
    // Carrier returned an activation code to download directly.
    data class StartDownload(val activation_code: String) : CarrierEntitlementUiState()
    // Carrier wants a web flow: open the isolated portal at [url].
    data class OpenPortal(val url: String) : CarrierEntitlementUiState()
    data object Done : CarrierEntitlementUiState()
    data class Failed(val message: String) : CarrierEntitlementUiState()
}
