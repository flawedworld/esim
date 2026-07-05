package app.grapheneos.esim.card

import android.content.Context
import android.telephony.TelephonyManager
import android.telephony.euicc.EuiccCardManager
import android.telephony.euicc.EuiccCardManager.ResultCallback
import android.telephony.euicc.EuiccManager
import android.telephony.euicc.EuiccNotification
import android.telephony.euicc.EuiccRulesAuthTable
import android.service.euicc.EuiccProfileInfo
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout

// Coroutine wrapper around EuiccCardManager (the @SystemApi low-level
// eUICC channel — NOT EuiccManager).
//
// EuiccCardManager exposes every operation as `(card_id, executor,
// callback) -> void`; we convert each to a `suspend` function so
// LpaEuiccService.onXxx can be a straight-line coroutine.

class EuiccCardClient(
    private val card_manager: EuiccCardManager,
    private val euicc_manager: EuiccManager,
    private val executor: Executor = default_executor,
) {

    // EID lives on EuiccManager (not EuiccCardManager) — the card-side
    // class only exposes the "request" RPC family that returns ASN.1
    // blobs to forward to the SM-DP+. EuiccManager.getEid is synchronous
    // and requires READ_PRIVILEGED_PHONE_STATE.
    fun get_eid(): String? = euicc_manager.eid

    suspend fun get_all_profiles(card_id: String): Array<EuiccProfileInfo> =
        await { cb -> card_manager.requestAllProfiles(card_id, executor, cb) }

    // ---- download cluster (M2) -----------------------------------------

    suspend fun get_euicc_challenge(card_id: String): ByteArray =
        await { cb -> card_manager.requestEuiccChallenge(card_id, executor, cb) }

    suspend fun get_euicc_info_1(card_id: String): ByteArray =
        await { cb -> card_manager.requestEuiccInfo1(card_id, executor, cb) }

    suspend fun authenticate_server(
        card_id: String,
        matching_id: String?,
        server_signed_1: ByteArray,
        server_signature_1: ByteArray,
        euicc_ci_pk_id_to_be_used: ByteArray,
        server_certificate: ByteArray,
    ): ByteArray = await { cb ->
        card_manager.authenticateServer(
            card_id,
            // The framework's EuiccPort.authenticateServer NPEs on a null
            // matchingId (it calls addChildAsString(TAG_CTX_0, matchingId)).
            // Per its contract the value is "the activation code or an empty
            // string", so coalesce null (e.g. an SM-DS root query, which has
            // no matchingId) to "" rather than crashing with RESULT_UNKNOWN.
            matching_id ?: "",
            server_signed_1,
            server_signature_1,
            euicc_ci_pk_id_to_be_used,
            server_certificate,
            executor,
            cb,
        )
    }

    suspend fun prepare_download(
        card_id: String,
        hash_cc: ByteArray?,
        smdp_signed_2: ByteArray,
        smdp_signature_2: ByteArray,
        smdp_certificate: ByteArray,
    ): ByteArray = await { cb ->
        card_manager.prepareDownload(
            card_id,
            hash_cc,
            smdp_signed_2,
            smdp_signature_2,
            smdp_certificate,
            executor,
            cb,
        )
    }

    suspend fun load_bound_profile_package(
        card_id: String,
        bound_profile_package: ByteArray,
    ): ByteArray = await { cb ->
        card_manager.loadBoundProfilePackage(card_id, bound_profile_package, executor, cb)
    }

    suspend fun cancel_session(
        card_id: String,
        transaction_id: ByteArray,
        reason: Int,
    ): ByteArray = await { cb ->
        card_manager.cancelSession(card_id, transaction_id, reason, executor, cb)
    }

    suspend fun get_profile(card_id: String, iccid: String): EuiccProfileInfo =
        await { cb -> card_manager.requestProfile(card_id, iccid, executor, cb) }

    suspend fun disable_profile(card_id: String, iccid: String, refresh: Boolean) {
        await<Void?> { cb -> card_manager.disableProfile(card_id, iccid, refresh, executor, cb) }
    }

    // switch_to_profile returns the now-active EuiccProfileInfo per the
    // API; we discard the result since callers re-query from the
    // ProfileRepository, but the typed callback must match.
    //
    // port_index selects the MEP (Multiple Enabled Profiles) port to
    // enable the profile on. On single-port eUICCs the framework passes
    // DEFAULT_PORT_INDEX (0); the port-aware EuiccCardManager overload
    // handles both, so we always route through it.
    suspend fun switch_to_profile(
        card_id: String,
        iccid: String,
        refresh: Boolean,
        port_index: Int = TelephonyManager.DEFAULT_PORT_INDEX,
    ): EuiccProfileInfo? = await { cb ->
        card_manager.switchToProfile(card_id, iccid, port_index, refresh, executor, cb)
    }

    suspend fun set_nickname(card_id: String, iccid: String, nickname: String?) {
        await<Void?> { cb -> card_manager.setNickname(card_id, iccid, nickname, executor, cb) }
    }

    suspend fun delete_profile(card_id: String, iccid: String) {
        await<Void?> { cb -> card_manager.deleteProfile(card_id, iccid, executor, cb) }
    }

    suspend fun reset_memory(card_id: String, options: Int) {
        await<Void?> { cb -> card_manager.resetMemory(card_id, options, executor, cb) }
    }

    suspend fun get_default_smdp_address(card_id: String): String =
        await { cb -> card_manager.requestDefaultSmdpAddress(card_id, executor, cb) }

    suspend fun set_default_smdp_address(card_id: String, address: String) {
        await<Void?> { cb -> card_manager.setDefaultSmdpAddress(card_id, address, executor, cb) }
    }

    suspend fun get_smds_address(card_id: String): String =
        await { cb -> card_manager.requestSmdsAddress(card_id, executor, cb) }

    suspend fun get_rules_auth_table(card_id: String): EuiccRulesAuthTable =
        await { cb -> card_manager.requestRulesAuthTable(card_id, executor, cb) }

    suspend fun list_notifications(card_id: String, events: Int): Array<EuiccNotification> =
        await { cb -> card_manager.listNotifications(card_id, events, executor, cb) }

    suspend fun retrieve_notification_list(
        card_id: String,
        events: Int,
    ): Array<EuiccNotification> =
        await { cb -> card_manager.retrieveNotificationList(card_id, events, executor, cb) }

    suspend fun retrieve_notification(card_id: String, seq: Int): EuiccNotification =
        await { cb -> card_manager.retrieveNotification(card_id, seq, executor, cb) }

    suspend fun remove_notification_from_list(card_id: String, seq: Int) {
        await<Void?> { cb -> card_manager.removeNotificationFromList(card_id, seq, executor, cb) }
    }

    // ---- internal ----

    // Bridge an EuiccCardManager async callback into a suspend call. The
    // whole thing is bounded by withTimeout so a framework/modem stall that
    // NEVER fires the callback surfaces as a TimeoutCancellationException
    // (which cancels the continuation) instead of hanging the download
    // forever. On timeout/cancel the callback's isActive guard drops any
    // late result harmlessly.
    private suspend inline fun <T> await(
        crossinline launch: (ResultCallback<T>) -> Unit,
    ): T = withTimeout(CARD_OP_TIMEOUT_MS) {
        suspendCancellableCoroutine { cont ->
            val callback = ResultCallback<T> { result_code, result ->
                if (!cont.isActive) return@ResultCallback
                if (result_code == EuiccCardManager.RESULT_OK) {
                    @Suppress("UNCHECKED_CAST")
                    cont.resume(result as T)
                } else {
                    cont.resumeWithException(EuiccCardException(result_code))
                }
            }
            launch(callback)
        }
    }

    companion object {
        // Upper bound for a single eUICC operation. Real ES10 ops complete
        // in well under a second; loadBoundProfilePackage is the slowest but
        // is chunked. 60s is generous headroom while still guaranteeing we
        // never hang forever on a wedged modem/framework callback.
        private const val CARD_OP_TIMEOUT_MS = 60_000L

        private val default_executor: Executor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "eSIM-card-io").apply { isDaemon = true }
        }

        fun from(context: Context): EuiccCardClient {
            val card = context.getSystemService(EuiccCardManager::class.java)
                ?: error("EuiccCardManager unavailable on this device")
            val mgr = context.getSystemService(EuiccManager::class.java)
                ?: error("EuiccManager unavailable on this device")
            return EuiccCardClient(card, mgr)
        }
    }
}

class EuiccCardException(val result_code: Int) :
    RuntimeException("EuiccCardManager returned error $result_code")
