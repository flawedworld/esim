package app.grapheneos.esim.service

import android.telephony.euicc.EuiccNotification
import android.util.Log
import app.grapheneos.esim.card.EuiccCardClient
import app.grapheneos.esim.rsp.ActivationCode
import app.grapheneos.esim.rsp.AuthenticateClientResponse
import app.grapheneos.esim.rsp.AuthenticateServerResponse
import app.grapheneos.esim.rsp.ConfirmationCode
import app.grapheneos.esim.rsp.EsNineClient
import app.grapheneos.esim.rsp.EuiccChallenge
import app.grapheneos.esim.rsp.EuiccInfo1
import app.grapheneos.esim.rsp.PrepareDownloadResponse
import app.grapheneos.esim.rsp.ProfileMetadata
import app.grapheneos.esim.rsp.ServerSigned1

// SGP.22 download state machine.
//
//   INIT → INITIATED → AUTHENTICATING → AUTH_OK
//        → DOWNLOADING → INSTALLED → NOTIFIED
//
// Each step persists a SessionSnapshot before invoking the next side-
// effect. We deliberately do NOT resume a half-finished download across
// process death: an interrupted SGP.22 session cannot be safely continued
// (the eUICC's in-RAM session nonce/state is gone after a reboot, and
// resuming mid-BPP-load risks a wedged profile). Instead the snapshot is
// used the other way — on next boot BootCompletedReceiver.cleanup_stale_
// sessions() reads any leftover snapshots and cancels those transactions
// with the SM-DP+, then clears them, so the matchingId is freed and the
// user simply restarts the download. Persist-to-cancel, not persist-to-
// resume. SM-DS discovery (§8) recurses into another instance of this
// class against the eventEntry's RSP server address.
//
// Cancellation is mandatory on any failure: both the
// eUICC and the SM-DP+ must learn the session is dead.

enum class DownloadState {
    INIT, INITIATED, AUTHENTICATING, AUTH_OK, DOWNLOADING, INSTALLED, NOTIFIED
}

class DownloadException(
    val state: DownloadState,
    message: String,
    cause: Throwable? = null,
) : RuntimeException(message, cause)

class ConfirmationCodeRequiredException(
    val transaction_id: String,
    val metadata: ProfileMetadata?,
) : RuntimeException("Confirmation code required")

class ProfileDownloadTransaction(
    private val card_client: EuiccCardClient,
    private val es9_client: EsNineClient,
    private val session_store: SessionStore,
    private val card_id: String,
    private val slot_id: Int,
    private val notification_pump: NotificationPump =
        NotificationPump(card_client, es9_client),
    private val progress_listener: ((DownloadState) -> Unit)? = null,
) {

    suspend fun download(
        activation_code: ActivationCode,
        confirmation_code: String? = null,
        switch_after_download: Boolean = false,
        allow_policy_rules: Boolean = false,
    ): DownloadResult {
        return run_download(
            activation_code,
            confirmation_code,
            switch_after_download,
            allow_policy_rules,
            depth = 0,
        )
    }

    private fun emit(state: DownloadState) {
        progress_listener?.invoke(state)
    }

    // Walk the SGP.22 mutual-auth flow only as far as authenticate_client
    // and return the profile metadata (or SM-DS event entries). Used by
    // onGetDownloadableSubscriptionMetadata so Settings can preview a
    // profile and so the framework knows whether to launch the
    // confirmation-code resolution dialog before invoking the full
    // download.
    suspend fun fetch_metadata(activation_code: ActivationCode): MetadataResult {
        val challenge = EuiccChallenge(card_client.get_euicc_challenge(card_id))
        val info_1 = EuiccInfo1(card_client.get_euicc_info_1(card_id))
        val initiated =
            es9_client.initiate_authentication(activation_code.smdp_fqdn, challenge, info_1)
        verify_fqdn_match(
            activation_code.smdp_fqdn,
            initiated.server_signed_1,
            initiated.transaction_id,
        )
        val auth_resp = AuthenticateServerResponse(
            card_client.authenticate_server(
                card_id,
                activation_code.matching_id,
                initiated.server_signed_1,
                initiated.server_signature_1,
                initiated.euicc_ci_pk_id_to_be_used,
                initiated.server_certificate,
            )
        )
        val client_response = es9_client.authenticate_client(
            activation_code.smdp_fqdn,
            initiated.transaction_id,
            auth_resp,
        )
        // Once we've inspected the metadata we cannot continue this same
        // session — it would burn the eUICC nonce. Cancel both legs.
        runCatching {
            cancel_quiet(
                activation_code.smdp_fqdn,
                initiated.transaction_id,
                reason = 0,
                txn_bytes = auth_resp.transaction_id,
            )
        }
        return when (client_response) {
            is AuthenticateClientResponse.Profile -> MetadataResult.Profile(
                metadata = client_response.profile_metadata,
                confirmation_code_required = client_response.confirmation_code_required,
            )
            is AuthenticateClientResponse.Discovery -> MetadataResult.Discovery(
                event_entries = client_response.event_entries,
            )
        }
    }

    private suspend fun run_download(
        ac: ActivationCode,
        confirmation_code: String?,
        switch_after_download: Boolean,
        allow_policy_rules: Boolean,
        depth: Int,
    ): DownloadResult {
        require(depth < MAX_DISCOVERY_DEPTH) {
            "SM-DS discovery recursion exceeded (depth=$depth)"
        }

        // ---- INIT → INITIATED ----
        emit(DownloadState.INIT)
        val challenge = EuiccChallenge(card_client.get_euicc_challenge(card_id))
        val info_1 = EuiccInfo1(card_client.get_euicc_info_1(card_id))
        val initiated = es9_client.initiate_authentication(ac.smdp_fqdn, challenge, info_1)
        emit(DownloadState.INITIATED)

        // SGP.22 §3.1.2 mandatory check: the SM-DP+
        // FQDN we POSTed to must equal the FQDN inside the server-signed
        // payload. The eUICC also enforces this at authenticate_server,
        // but checking here lets us abort before the eUICC consumes its
        // nonce.
        verify_fqdn_match(ac.smdp_fqdn, initiated.server_signed_1, initiated.transaction_id)

        val txn_id = initiated.transaction_id
        var snapshot = SessionSnapshot(
            transaction_id = txn_id,
            state = DownloadState.INITIATED.name,
            smdp_fqdn = ac.smdp_fqdn,
            matching_id = ac.matching_id,
            confirmation_code_required = ac.confirmation_code_required,
            card_id = card_id,
            slot_id = slot_id,
        )
        session_store.save(snapshot)

        // ---- INITIATED → AUTHENTICATING ----
        val auth_resp = try {
            AuthenticateServerResponse(
                card_client.authenticate_server(
                    card_id,
                    ac.matching_id,
                    initiated.server_signed_1,
                    initiated.server_signature_1,
                    initiated.euicc_ci_pk_id_to_be_used,
                    initiated.server_certificate,
                )
            )
        } catch (e: Exception) {
            cancel_quiet(ac.smdp_fqdn, txn_id, reason = 0)
            throw DownloadException(DownloadState.AUTHENTICATING, "authenticate_server failed", e)
        }
        snapshot = snapshot.copy(state = DownloadState.AUTHENTICATING.name)
        session_store.save(snapshot)
        emit(DownloadState.AUTHENTICATING)

        // ---- AUTHENTICATING → AUTH_OK ----
        val client_response = try {
            es9_client.authenticate_client(ac.smdp_fqdn, txn_id, auth_resp)
        } catch (e: Exception) {
            cancel_quiet(ac.smdp_fqdn, txn_id, reason = 0, txn_bytes = auth_resp.transaction_id)
            throw DownloadException(DownloadState.AUTHENTICATING, "authenticate_client failed", e)
        }
        snapshot = snapshot.copy(state = DownloadState.AUTH_OK.name)
        session_store.save(snapshot)
        emit(DownloadState.AUTH_OK)

        return when (client_response) {
            is AuthenticateClientResponse.Discovery -> {
                // SM-DS path: each event entry points at an SM-DP+ that
                // has a profile waiting. SGP.22 ships the first match
                // (or all of them sequentially); we follow each in turn.
                session_store.clear(txn_id)
                val discovered = client_response.event_entries.firstOrNull()
                    ?: throw DownloadException(
                        DownloadState.AUTH_OK,
                        "SM-DS returned no event entries",
                    )
                val recursed = ActivationCode(
                    smdp_fqdn = discovered.rsp_server_address,
                    matching_id = discovered.event_id,
                    smdp_oid = null,
                    confirmation_code_required = false,
                )
                run_download(
                    recursed,
                    confirmation_code,
                    switch_after_download,
                    allow_policy_rules,
                    depth + 1,
                )
            }
            is AuthenticateClientResponse.Profile ->
                continue_profile_download(
                    ac, client_response, confirmation_code, switch_after_download,
                    auth_resp.transaction_id, snapshot,
                )
        }
    }

    private suspend fun continue_profile_download(
        ac: ActivationCode,
        response: AuthenticateClientResponse.Profile,
        confirmation_code: String?,
        switch_after_download: Boolean,
        txn_bytes: ByteArray,
        snapshot_in: SessionSnapshot,
    ): DownloadResult {
        val txn_id = response.transaction_id

        if (response.confirmation_code_required && confirmation_code == null) {
            throw ConfirmationCodeRequiredException(txn_id, response.profile_metadata)
        }

        // SGP.22 §3.1.3: a profile carrying Profile Policy Rules requires
        // the user's consent before installation. The SM-DP+ enforces this
        // during authenticate_client — it refuses with status 8.8.5 until
        // consent is signalled — which LpaEuiccService maps to the
        // framework's RESOLVABLE_ERROR_POLICY_RULES dialog and re-invokes
        // the download once the user accepts (see classify_download_failure).

        val hash_cc = if (response.confirmation_code_required && confirmation_code != null) {
            ConfirmationCode.hash_cc(confirmation_code, txn_bytes)
        } else null

        // ---- AUTH_OK → DOWNLOADING ----
        val prepare = try {
            PrepareDownloadResponse(
                card_client.prepare_download(
                    card_id,
                    hash_cc,
                    response.smdp_signed_2,
                    response.smdp_signature_2,
                    response.smdp_certificate,
                )
            )
        } catch (e: Exception) {
            cancel_quiet(ac.smdp_fqdn, txn_id, reason = 0, txn_bytes = txn_bytes)
            throw DownloadException(DownloadState.DOWNLOADING, "prepare_download failed", e)
        }
        var snapshot = snapshot_in.copy(state = DownloadState.DOWNLOADING.name)
        session_store.save(snapshot)
        emit(DownloadState.DOWNLOADING)

        val bpp = try {
            es9_client.get_bound_profile_package(ac.smdp_fqdn, txn_id, prepare)
        } catch (e: Exception) {
            cancel_quiet(ac.smdp_fqdn, txn_id, reason = 0, txn_bytes = txn_bytes)
            throw DownloadException(
                DownloadState.DOWNLOADING, "get_bound_profile_package failed", e,
            )
        }

        // Snapshot the iccid set BEFORE the load so we can identify
        // the newly-installed profile post-load. The SM-DP+ does not
        // always populate ProfileMetadata.iccid in authenticate_client
        // (it is OPTIONAL in SGP.22), so this is the most reliable
        // way to drive switch_after_download.
        val iccids_before: Set<String> = try {
            card_client.get_all_profiles(card_id).map { it.iccid }.toSet()
        } catch (e: Exception) {
            Log.w(TAG, "pre-install profile snapshot failed (non-fatal)", e)
            emptySet()
        }

        // ---- DOWNLOADING → INSTALLED ----
        try {
            card_client.load_bound_profile_package(card_id, bpp.der)
        } catch (e: Exception) {
            cancel_quiet(ac.smdp_fqdn, txn_id, reason = 0, txn_bytes = txn_bytes)
            throw DownloadException(DownloadState.INSTALLED, "load_bound_profile_package failed", e)
        }
        snapshot = snapshot.copy(state = DownloadState.INSTALLED.name)
        session_store.save(snapshot)
        emit(DownloadState.INSTALLED)

        val installed_iccid = response.profile_metadata?.iccid
            ?: try {
                val after = card_client.get_all_profiles(card_id).map { it.iccid }.toSet()
                (after - iccids_before).singleOrNull()
            } catch (e: Exception) {
                Log.w(TAG, "post-install profile diff failed (non-fatal)", e)
                null
            }

        // ---- INSTALLED → NOTIFIED ----
        // SGP.22 §3.5 mandates dispatch of the pendingNotification list
        // produced by loadBoundProfilePackage. Anything left undelivered
        // here stays queued on the eUICC and BootCompletedReceiver
        // retries it next boot, so this call is best-effort.
        try {
            // EVENT_INSTALL is the bit set on a notification produced
            // by a successful install. We drain only that subset to
            // avoid POSTing enable/disable/delete notifications from
            // unrelated past sessions out-of-order.
            notification_pump.drain(card_id, EuiccNotification.EVENT_INSTALL)
        } catch (e: Exception) {
            Log.w(TAG, "post-install notification dispatch failed (non-fatal)", e)
        }
        snapshot = snapshot.copy(state = DownloadState.NOTIFIED.name)
        session_store.save(snapshot)
        emit(DownloadState.NOTIFIED)
        session_store.clear(txn_id)

        if (switch_after_download && installed_iccid != null) {
            try {
                card_client.switch_to_profile(card_id, installed_iccid, refresh = true)
            } catch (e: Exception) {
                Log.w(TAG, "switch_to_profile after download failed", e)
            }
        } else if (switch_after_download) {
            Log.w(TAG, "switch_after_download requested but installed iccid unknown")
        }

        return DownloadResult(
            transaction_id = txn_id,
            iccid = installed_iccid,
            metadata = response.profile_metadata,
        )
    }

    private suspend fun verify_fqdn_match(
        expected_fqdn: String,
        server_signed_1: ByteArray,
        transaction_id: String,
    ) {
        // Fail CLOSED: if serverSigned1.serverAddress can't be parsed we do
        // NOT proceed. This is the mandatory §3.1.2 check; a payload we
        // can't verify is treated as a mismatch (abort + cancel), not
        // deferred. (The eUICC also enforces the match at authenticateServer,
        // but the LPA-layer check must not be silently skippable.)
        val signed_address = try {
            ServerSigned1(server_signed_1).server_address
        } catch (e: Exception) {
            android.util.Log.w(TAG, "ServerSigned1.serverAddress unparseable; aborting", e)
            runCatching { es9_client.cancel_session(expected_fqdn, transaction_id, ByteArray(0)) }
            throw DownloadException(
                DownloadState.INITIATED,
                "ServerSigned1.serverAddress could not be parsed; cannot verify SM-DP+ identity",
            )
        }
        if (!app.grapheneos.esim.rsp.FqdnMatcher.equal(expected_fqdn, signed_address)) {
            // The SM-DP+ has a session open against `expected_fqdn` —
            // tell it to drop the session before we abandon it.
            try {
                es9_client.cancel_session(expected_fqdn, transaction_id, ByteArray(0))
            } catch (_: Exception) {
                // best-effort — the SM-DP+ will time the session out anyway
            }
            throw DownloadException(
                DownloadState.INITIATED,
                "ServerSigned1.serverAddress=$signed_address does not match SM-DP+ $expected_fqdn",
            )
        }
    }

    private suspend fun cancel_quiet(
        smdp_fqdn: String,
        transaction_id: String,
        reason: Int,
        txn_bytes: ByteArray? = null,
    ) {
        // SGP.22 §5.6.2 / §7.4: BOTH legs must be told the session is
        // dead. Cancel each independently so a failure of one still lets
        // the other proceed. The eUICC leg only runs when we have the
        // transaction bytes; the SM-DP+ leg ALWAYS runs — with the
        // eUICC-produced CancelSessionResponse when available, else a
        // bare-minimum empty payload so the SM-DP+ still frees the
        // matchingId (mirrors BootCompletedReceiver's stale-session cleanup).
        val card_payload = txn_bytes?.let {
            runCatching { card_client.cancel_session(card_id, it, reason) }
                .onFailure { e -> Log.w(TAG, "eUICC cancel_session failed", e) }
                .getOrNull()
        }
        runCatching {
            es9_client.cancel_session(smdp_fqdn, transaction_id, card_payload ?: ByteArray(0))
        }.onFailure { e -> Log.w(TAG, "SM-DP+ cancel_session failed (non-fatal)", e) }
        session_store.clear(transaction_id)
    }

    // SM-DS discovery (SGP.22 §3.6 / §8): query a discovery server and
    // enumerate the profiles waiting for this eUICC, WITHOUT downloading
    // any of them. Each returned event entry points at an RSP server; we
    // probe it — if it responds as another SM-DS we recurse (cascade),
    // otherwise it's an SM-DP+ with a profile we surface to the caller.
    //
    // This is intentionally a read-only enumeration: unlike run_download it
    // never installs a profile. It is only ever reached from an explicit
    // user action / the getDefaultDownloadableSubscriptionList callback.
    suspend fun discover(smds_fqdn: String): List<DiscoveredProfile> =
        discover_at(smds_fqdn, matching_id = null, depth = 0, seen = HashSet())

    private suspend fun discover_at(
        rsp_fqdn: String,
        matching_id: String?,
        depth: Int,
        seen: MutableSet<String>,
    ): List<DiscoveredProfile> {
        if (depth >= MAX_DISCOVERY_DEPTH) {
            Log.w(TAG, "SM-DS cascade depth limit reached at $rsp_fqdn")
            return emptyList()
        }
        // Guard against a cascade that loops back on itself.
        if (!seen.add("$rsp_fqdn/${matching_id.orEmpty()}")) return emptyList()

        val probe = ActivationCode(
            smdp_fqdn = rsp_fqdn,
            matching_id = matching_id,
            smdp_oid = null,
            confirmation_code_required = false,
        )
        return when (val result = fetch_metadata(probe)) {
            is MetadataResult.Profile -> listOf(
                DiscoveredProfile(
                    smdp_fqdn = rsp_fqdn,
                    matching_id = matching_id,
                    metadata = result.metadata,
                )
            )
            is MetadataResult.Discovery ->
                // Cascade: probe each pointed-at server in turn. An entry
                // is an SM-DP+ (→ Profile) or another SM-DS (→ Discovery);
                // the probe result tells us which, so we don't need the
                // entry to be pre-typed.
                result.event_entries.flatMap { entry ->
                    runCatching {
                        discover_at(entry.rsp_server_address, entry.event_id, depth + 1, seen)
                    }.getOrElse {
                        Log.w(TAG, "SM-DS cascade probe of ${entry.rsp_server_address} failed", it)
                        emptyList()
                    }
                }
        }
    }

    private companion object {
        const val TAG = "eSIM/Download"
        const val MAX_DISCOVERY_DEPTH = 4
    }
}

// A profile found via SM-DS discovery, not yet downloaded. The caller
// turns this into an LPA activation code / DownloadableSubscription and
// runs a normal download when the user picks it.
data class DiscoveredProfile(
    val smdp_fqdn: String,
    val matching_id: String?,
    val metadata: ProfileMetadata?,
) {
    // Reconstruct the GSMA activation code for the eventual download.
    fun to_activation_code(): String =
        "LPA:1\$$smdp_fqdn\$${matching_id.orEmpty()}"
}

data class DownloadResult(
    val transaction_id: String,
    val iccid: String?,
    val metadata: ProfileMetadata?,
)

sealed class MetadataResult {
    data class Profile(
        val metadata: ProfileMetadata?,
        val confirmation_code_required: Boolean,
    ) : MetadataResult()

    data class Discovery(
        val event_entries: List<app.grapheneos.esim.rsp.EventEntry>,
    ) : MetadataResult()
}
