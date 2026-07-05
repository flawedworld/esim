package app.grapheneos.esim.service

import android.os.Bundle
import android.service.euicc.DownloadSubscriptionResult
import android.service.euicc.EuiccService
import android.service.euicc.GetDefaultDownloadableSubscriptionListResult
import android.service.euicc.GetDownloadableSubscriptionMetadataResult
import android.service.euicc.GetEuiccProfileInfoListResult
import android.telephony.euicc.DownloadableSubscription
import android.telephony.euicc.EuiccCardManager
import android.service.euicc.EuiccProfileInfo
import android.telephony.euicc.EuiccInfo
import android.util.Log
import app.grapheneos.esim.card.Es10Client
import app.grapheneos.esim.card.EuiccCardClient
import app.grapheneos.esim.data.EuiccSlotEnumerator
import app.grapheneos.esim.data.Settings
import app.grapheneos.esim.rsp.ActivationCode
import app.grapheneos.esim.rsp.EsNineClient
import app.grapheneos.esim.rsp.EsNineException
import app.grapheneos.esim.rsp.EsNineStatusCode
import app.grapheneos.esim.rsp.EuiccInfoParser
import app.grapheneos.esim.rsp.ProfileMetadata
import kotlinx.coroutines.runBlocking

// EuiccService binder entry point. Long-running callbacks
// (download/switch/delete) hop their actual work to Dispatchers.IO via the
// EuiccCardClient executor and the EsNineClient withContext blocks; the
// caller blocks via runBlocking only on the await point, since the
// framework contract is synchronous (a single Int / result object must be
// returned). The write path drives the eUICC through EuiccCardClient (the
// EuiccCardManager @SystemApi wrapper) and ProfileDownloadTransaction.

class LpaEuiccService : EuiccService() {

    private val card_client by lazy { EuiccCardClient.from(applicationContext) }
    private val es9_client by lazy { EsNineClient.from(applicationContext) }
    private val session_store by lazy { SessionStore(applicationContext) }
    private val notification_pump by lazy { NotificationPump(card_client, es9_client) }
    private val es10 by lazy { Es10Client(applicationContext) }

    override fun onGetEid(slot_id: Int): String? {
        return runCatching {
            runBlocking { es10.get_eid() }
        }.getOrElse {
            Log.w(TAG, "onGetEid failed", it)
            null
        }
    }

    override fun onGetOtaStatus(slot_id: Int): Int = EUICC_OTA_NOT_NEEDED

    override fun onStartOtaIfNecessary(
        slot_id: Int,
        status_changed_callback: OtaStatusChangedCallback,
    ) {
        status_changed_callback.onOtaStatusChanged(EUICC_OTA_NOT_NEEDED)
    }

    override fun onGetDownloadableSubscriptionMetadata(
        slot_id: Int,
        subscription: DownloadableSubscription,
        force_deactivate_sim: Boolean,
    ): GetDownloadableSubscriptionMetadataResult {
        val card_id = resolve_card_id(slot_id)
            ?: return GetDownloadableSubscriptionMetadataResult(RESULT_FIRST_USER, null)
        val ac = parse_activation_code(subscription.encodedActivationCode)
            ?: return GetDownloadableSubscriptionMetadataResult(RESULT_FIRST_USER, null)
        return try {
            when (val meta = runBlocking { transaction(card_id, slot_id).fetch_metadata(ac) }) {
                is MetadataResult.Profile -> {
                    val filled = subscription_with_metadata(subscription, meta.metadata)
                    GetDownloadableSubscriptionMetadataResult(RESULT_OK, filled)
                }
                // SM-DS discovery returns a list of event entries rather
                // than a single profile; the metadata preview API only
                // models one subscription, so echo the original.
                is MetadataResult.Discovery ->
                    GetDownloadableSubscriptionMetadataResult(RESULT_OK, subscription)
            }
        } catch (e: Exception) {
            Log.w(TAG, "onGetDownloadableSubscriptionMetadata failed", e)
            GetDownloadableSubscriptionMetadataResult(RESULT_FIRST_USER, null)
        }
    }

    override fun onGetDefaultDownloadableSubscriptionList(
        slot_id: Int,
        force_deactivate_sim: Boolean,
    ): GetDefaultDownloadableSubscriptionListResult {
        // SM-DS discovery: query the configured discovery server for the
        // profiles waiting for this eUICC. NOTE: this sends the eUICC's EID
        // to the SM-DS. It runs whenever a privileged caller invokes this
        // callback (this is the standard AOSP contract), as well as from the
        // in-app "look up" button. The server is user-overridable via
        // Settings (defaults to the GSMA root SM-DS).
        val card_id = resolve_card_id(slot_id)
            ?: return GetDefaultDownloadableSubscriptionListResult(RESULT_FIRST_USER, null)
        return try {
            val smds = Settings(applicationContext).smds_address
            val found = runBlocking { transaction(card_id, slot_id).discover(smds) }
            val subscriptions = found.map { p ->
                subscription_with_metadata(
                    DownloadableSubscription.forActivationCode(p.to_activation_code()),
                    p.metadata,
                )
            }.toTypedArray()
            GetDefaultDownloadableSubscriptionListResult(RESULT_OK, subscriptions)
        } catch (e: Exception) {
            Log.w(TAG, "onGetDefaultDownloadableSubscriptionList (SM-DS discovery) failed", e)
            GetDefaultDownloadableSubscriptionListResult(RESULT_FIRST_USER, null)
        }
    }

    override fun onGetEuiccProfileInfoList(slot_id: Int): GetEuiccProfileInfoListResult {
        // ES10c GetProfilesInfo read directly over the OMAPI ISD-R channel.
        return try {
            val summaries = runBlocking { es10.get_all_profiles() }
            val profiles = summaries.map { s ->
                android.service.euicc.EuiccProfileInfo.Builder(s.iccid)
                    .setNickname(s.nickname)
                    .setProfileName(s.profile_name)
                    .setServiceProviderName(s.service_provider_name)
                    .setState(s.state)
                    .setProfileClass(s.profile_class)
                    .build()
            }.toTypedArray()
            GetEuiccProfileInfoListResult(
                RESULT_OK,
                profiles,
                is_slot_removable(slot_id),
            )
        } catch (e: Exception) {
            // Signal a real failure rather than RESULT_OK with an empty
            // list: an empty-but-OK result tells the framework/UI the
            // eUICC genuinely has zero profiles, masking the error. The
            // result object nulls the profile array for any non-OK code.
            Log.w(TAG, "onGetEuiccProfileInfoList failed", e)
            GetEuiccProfileInfoListResult(
                RESULT_FIRST_USER,
                null,
                is_slot_removable(slot_id),
            )
        }
    }

    override fun onGetEuiccInfo(slot_id: Int): EuiccInfo {
        // EuiccInfo carries a single free-form osVersion string. The eUICC
        // does not expose a distinct "OS version" over ES10b GetEUICCInfo1;
        // the closest machine-readable version we have is the SGP.22 SVN it
        // implements, so we report that as a bare "major.minor.rev" version
        // rather than dressing it up as a spec label in an OS-version field.
        return try {
            val info_1 = runBlocking { es10.get_euicc_info_1() }
            val svn = info_1?.let { EuiccInfoParser.extract_svn(it) }
            EuiccInfo(svn)
        } catch (e: Exception) {
            Log.w(TAG, "onGetEuiccInfo failed", e)
            EuiccInfo(null)
        }
    }

    override fun onDeleteSubscription(slot_id: Int, iccid: String): Int =
        run_card_op(slot_id) { card_id ->
            // Never attempt to delete a policy-protected or provisioning
            // profile (e.g. the factory satellite-SOS bootstrap profile).
            // See guard_deletable() — a compliant eUICC would reject it via
            // PPR2 anyway, but we must not even try.
            guard_deletable(card_id, iccid)
            card_client.delete_profile(card_id, iccid)
        }

    override fun onSwitchToSubscription(
        slot_id: Int,
        iccid: String?,
        force_deactivate_sim: Boolean,
    ): Int = switch_to(slot_id, iccid, android.telephony.TelephonyManager.DEFAULT_PORT_INDEX)

    override fun onSwitchToSubscriptionWithPort(
        slot_id: Int,
        port_index: Int,
        iccid: String?,
        force_deactivate_sim: Boolean,
    ): Int = switch_to(slot_id, iccid, port_index)

    // Enabling (switch to iccid) vs disabling (iccid == null) the profile
    // on the given slot. On MEP (Multiple Enabled Profiles) eUICCs
    // port_index selects which port to enable the profile on; the
    // non-port onSwitchToSubscription overload passes DEFAULT_PORT_INDEX.
    // A disable targets the profile currently enabled on the eUICC (the
    // eUICC knows its port), so port_index only applies to the enable path.
    private fun switch_to(slot_id: Int, iccid: String?, port_index: Int): Int =
        run_card_op(slot_id) { card_id ->
            if (iccid == null) {
                val enabled = card_client.get_all_profiles(card_id)
                    .firstOrNull { it.state == EuiccProfileInfo.PROFILE_STATE_ENABLED }
                if (enabled != null) {
                    // Do not disable a profile marked "do not disable" (PPR1).
                    guard_disablable(card_id, enabled.iccid)
                    card_client.disable_profile(card_id, enabled.iccid, refresh = true)
                }
            } else {
                card_client.switch_to_profile(card_id, iccid, refresh = true, port_index = port_index)
            }
        }

    override fun onUpdateSubscriptionNickname(
        slot_id: Int,
        iccid: String,
        nickname: String?,
    ): Int = run_card_op(slot_id) { card_id ->
        card_client.set_nickname(card_id, iccid, nickname)
    }

    @Deprecated("Pre-Q overload kept only because the abstract base requires it.")
    override fun onEraseSubscriptions(slot_id: Int): Int =
        onEraseSubscriptions(
            slot_id,
            EuiccCardManager.RESET_OPTION_DELETE_OPERATIONAL_PROFILES,
        )

    override fun onEraseSubscriptions(slot_id: Int, options: Int): Int =
        run_card_op(slot_id) { card_id ->
            // SGP.22 §5.7.20 (ES10c.EuiccMemoryReset): resetMemory deletes
            // only the categories named in `options` — Operational and/or
            // (field-loaded) Test profiles. Provisioning profiles are NEVER
            // a resetMemory target, so the factory satellite-SOS bootstrap
            // profile survives an erase by spec. We defensively mask the
            // options to just those two categories (plus default-SM-DP+
            // reset) so we can never pass a future/unknown bit that might
            // widen the wipe to provisioning profiles.
            val safe_options = options and RESET_OPTIONS_MASK
            card_client.reset_memory(card_id, safe_options)
        }

    // The framework calls this to ask us to persist a bit that survives a
    // factory reset so profiles are NOT erased on first boot — an assumption
    // that only applies to OS images which erase eSIMs on first boot. Here
    // profiles are retained by default and only wiped when the user ticks the
    // "erase eSIMs" box in Settings' factory-reset flow (that choice drives
    // RecoverySystem.rebootWipeUserData(wipeEuicc=true) → wipeEuiccData; an
    // unticked box calls removeEuiccInvisibleSubs, which keeps user profiles).
    // So there is nothing to persist here and returning RESULT_OK (success,
    // no-op) is correct — the framework treats RESULT_OK purely as an ack and
    // performs no erase of its own.
    override fun onRetainSubscriptionsForFactoryReset(slot_id: Int): Int = RESULT_OK

    override fun onDownloadSubscription(
        slot_id: Int,
        subscription: DownloadableSubscription,
        switch_after_download: Boolean,
        force_deactivate_sim: Boolean,
        resolved_bundle: Bundle?,
    ): DownloadSubscriptionResult {
        val card_int_id = card_int_id_for(slot_id) ?: -1
        val card_id = resolve_card_id(slot_id)
            ?: return DownloadSubscriptionResult(RESULT_FIRST_USER, 0, card_int_id)
        val ac = parse_activation_code(subscription.encodedActivationCode)
            ?: return DownloadSubscriptionResult(RESULT_FIRST_USER, 0, card_int_id)

        // A confirmation code supplied by the user through the resolution
        // activity (ACTION_RESOLVE_RESOLVABLE_ERRORS) is delivered back to
        // us in resolved_bundle under EXTRA_RESOLUTION_CONFIRMATION_CODE.
        val confirmation_code = resolved_bundle
            ?.getString(EXTRA_RESOLUTION_CONFIRMATION_CODE)
            ?.takeIf { it.isNotEmpty() }

        // Whether the user has consented to the profile's Profile Policy
        // Rules through the resolution activity. The framework re-invokes
        // this callback with this boolean set true after we return
        // RESOLVABLE_ERROR_POLICY_RULES and the user accepts.
        val allow_policy_rules = resolved_bundle
            ?.getBoolean(EXTRA_RESOLUTION_ALLOW_POLICY_RULES, false) ?: false

        return try {
            runBlocking {
                transaction(card_id, slot_id).download(
                    activation_code = ac,
                    confirmation_code = confirmation_code,
                    switch_after_download = switch_after_download,
                    allow_policy_rules = allow_policy_rules,
                )
            }
            DownloadSubscriptionResult(RESULT_OK, 0, card_int_id)
        } catch (e: ConfirmationCodeRequiredException) {
            // Ask the framework to launch our resolution activity to
            // collect the confirmation code, then re-invoke this callback
            // with it in resolved_bundle.
            Log.i(TAG, "Confirmation code required; requesting resolution")
            DownloadSubscriptionResult(
                RESULT_RESOLVABLE_ERRORS,
                RESOLVABLE_ERROR_CONFIRMATION_CODE,
                card_int_id,
            )
        } catch (e: Exception) {
            Log.w(TAG, "onDownloadSubscription failed", e)
            classify_download_failure(e, card_int_id, allow_policy_rules)
        }
    }

    // Walks a download failure to its root cause and maps it to the
    // closest framework result. EsNineExceptions carry typed SGP.22
    // status codes; known-bad confirmation codes
    // are re-raised as RESOLVABLE_ERROR_CONFIRMATION_CODE so the user
    // gets another chance.
    private fun classify_download_failure(
        e: Throwable,
        card_int_id: Int,
        allow_policy_rules: Boolean,
    ): DownloadSubscriptionResult {
        val es9 = root_es9_exception(e)
        val typed = es9?.typed_code
        when (typed) {
            is EsNineStatusCode.ConfirmationCodeMissing,
            is EsNineStatusCode.ConfirmationCodeInvalid -> {
                Log.i(TAG, "SM-DP+ rejected confirmation code; re-prompting")
                return DownloadSubscriptionResult(
                    RESULT_RESOLVABLE_ERRORS,
                    RESOLVABLE_ERROR_CONFIRMATION_CODE,
                    card_int_id,
                )
            }
            is EsNineStatusCode.ConfirmationCodeRetriesExceeded -> {
                Log.w(TAG, "Confirmation code retries exhausted")
                return DownloadSubscriptionResult(RESULT_FIRST_USER, 0, card_int_id)
            }
            is EsNineStatusCode.ProfilePolicyMismatch -> {
                // SGP.22 subject 8.8.5: the profile carries Profile Policy
                // Rules the user has not yet accepted. Ask the framework to
                // launch the policy-rule resolution dialog; it re-invokes
                // onDownloadSubscription with EXTRA_RESOLUTION_ALLOW_POLICY_RULES
                // once the user consents. If we already had consent and the
                // SM-DP+ still refuses, treat it as a terminal failure rather
                // than looping the dialog forever.
                if (allow_policy_rules) {
                    Log.w(TAG, "Profile policy rules already accepted but SM-DP+ still refused")
                    return DownloadSubscriptionResult(RESULT_FIRST_USER, 0, card_int_id)
                }
                Log.i(TAG, "Profile policy rules require user consent; requesting resolution")
                return DownloadSubscriptionResult(
                    RESULT_RESOLVABLE_ERRORS,
                    RESOLVABLE_ERROR_POLICY_RULES,
                    card_int_id,
                )
            }
            is EsNineStatusCode.MatchingIdAlreadyAssigned,
            is EsNineStatusCode.InvalidMatchingId,
            is EsNineStatusCode.EuiccNotEligible,
            is EsNineStatusCode.DownloadRefused,
            is EsNineStatusCode.AuthenticationFailed,
            is EsNineStatusCode.TransactionExpired,
            is EsNineStatusCode.SmdpUnavailable,
            is EsNineStatusCode.Unknown -> {
                Log.w(TAG, "SM-DP+ error ${typed.javaClass.simpleName}", e)
                return DownloadSubscriptionResult(RESULT_FIRST_USER, 0, card_int_id)
            }
            null -> {
                Log.w(TAG, "Download failed (no SGP.22 status)", e)
                return DownloadSubscriptionResult(RESULT_FIRST_USER, 0, card_int_id)
            }
        }
    }

    private fun root_es9_exception(e: Throwable): EsNineException? {
        var cur: Throwable? = e
        while (cur != null) {
            if (cur is EsNineException) return cur
            cur = cur.cause
        }
        return null
    }

    private fun card_int_id_for(slot_id: Int): Int? =
        EuiccSlotEnumerator.list(applicationContext)
            .firstOrNull { it.slot_index == slot_id }
            ?.card_id

    // ---- profile-protection guards (satellite-SOS / provisioning) ----
    //
    // Some eUICCs ship with a factory-provisioned bootstrap profile used
    // for emergency services such as satellite SOS. It is a Provisioning-
    // class profile carrying Profile Policy Rules PPR2 (do-not-delete) and
    // usually PPR1 (do-not-disable). Deleting or disabling it could break
    // emergency connectivity, so we refuse those operations at the LPA
    // layer. This uses only public AOSP EuiccProfileInfo API
    // (getProfileClass / hasPolicyRule), so it is portable across devices
    // and does not hard-code any ICCID/EID.

    private suspend fun guard_deletable(card_id: String, iccid: String) {
        val info = runCatching { card_client.get_profile(card_id, iccid) }.getOrNull() ?: return
        if (info.profileClass == EuiccProfileInfo.PROFILE_CLASS_PROVISIONING ||
            info.hasPolicyRule(EuiccProfileInfo.POLICY_RULE_DO_NOT_DELETE)
        ) {
            throw ProfileProtectedException("delete", iccid)
        }
    }

    private suspend fun guard_disablable(card_id: String, iccid: String) {
        val info = runCatching { card_client.get_profile(card_id, iccid) }.getOrNull() ?: return
        if (info.hasPolicyRule(EuiccProfileInfo.POLICY_RULE_DO_NOT_DISABLE)) {
            throw ProfileProtectedException("disable", iccid)
        }
    }

    // ---- helpers ----

    private fun parse_activation_code(encoded: String?): ActivationCode? {
        if (encoded.isNullOrBlank()) return null
        return runCatching { ActivationCode.parse(encoded) }
            .onFailure { Log.w(TAG, "Bad activation code: $encoded", it) }
            .getOrNull()
    }

    private fun resolve_card_id(slot_id: Int): String? {
        return EuiccSlotEnumerator.list(applicationContext)
            .firstOrNull { it.slot_index == slot_id }
            ?.card_id_string
    }

    private fun is_slot_removable(slot_id: Int): Boolean {
        val info = EuiccSlotEnumerator.list(applicationContext)
            .firstOrNull { it.slot_index == slot_id }
        return info is app.grapheneos.esim.data.EuiccSlot.Removable
    }

    // Drain enable/disable/delete notifications after a lifecycle op.
    // Best-effort: a failed POST stays queued and BootCompletedReceiver
    // retries it. The "install" event is drained directly from
    // ProfileDownloadTransaction's post-install hook so we do not
    // double-process here.
    private suspend fun drain_lifecycle_notifications(card_id: String) {
        try {
            val mask = android.telephony.euicc.EuiccNotification.EVENT_ENABLE or
                android.telephony.euicc.EuiccNotification.EVENT_DISABLE or
                android.telephony.euicc.EuiccNotification.EVENT_DELETE
            notification_pump.drain(card_id, mask)
        } catch (e: Exception) {
            Log.w(TAG, "lifecycle notification drain failed (non-fatal)", e)
        }
    }

    // Construct a download transaction bound to a specific eUICC slot.
    private fun transaction(card_id: String, slot_id: Int): ProfileDownloadTransaction =
        ProfileDownloadTransaction(
            card_client = card_client,
            es9_client = es9_client,
            session_store = session_store,
            card_id = card_id,
            slot_id = slot_id,
            notification_pump = notification_pump,
        )

    // Run a single mutating EuiccCardClient operation on the slot's eUICC,
    // synchronously (the EuiccService contract returns a plain Int). Maps
    // success to RESULT_OK and any failure to RESULT_FIRST_USER, and
    // drains the resulting SGP.22 notification to the SM-DP+ best-effort.
    private inline fun run_card_op(slot_id: Int, crossinline op: suspend (String) -> Unit): Int {
        val card_id = resolve_card_id(slot_id) ?: return RESULT_FIRST_USER
        return try {
            runBlocking {
                op(card_id)
                drain_lifecycle_notifications(card_id)
            }
            RESULT_OK
        } catch (e: Exception) {
            Log.w(TAG, "card op on slot $slot_id failed", e)
            RESULT_FIRST_USER
        }
    }

    // Echo the caller's DownloadableSubscription enriched with the carrier
    // name resolved from the SM-DP+ metadata, for the Settings preview.
    private fun subscription_with_metadata(
        original: DownloadableSubscription,
        metadata: ProfileMetadata?,
    ): DownloadableSubscription {
        val name = metadata?.service_provider_name ?: metadata?.profile_name
        if (name.isNullOrBlank()) return original
        return DownloadableSubscription.forActivationCode(original.encodedActivationCode).apply {
            setCarrierName(name)
        }
    }

    private companion object {
        const val TAG = "eSIM/LpaEuiccService"

        // EuiccManager.EUICC_OTA_NOT_NEEDED is @SystemApi-tagged; the
        // public android.jar omits it, so we reference the stable AOSP
        // value here. (See EuiccManager.java in frameworks/base.)
        const val EUICC_OTA_NOT_NEEDED = 4

        // The only reset categories we ever allow through onEraseSubscriptions:
        // delete operational profiles, delete field-loaded test profiles, and
        // reset the default SM-DP+ address. Crucially this set does NOT include
        // (and there is no SGP.22 option for) deleting Provisioning profiles,
        // so masking to it guarantees a memory reset can never wipe the
        // factory satellite-SOS bootstrap profile.
        const val RESET_OPTIONS_MASK =
            EuiccCardManager.RESET_OPTION_DELETE_OPERATIONAL_PROFILES or
                EuiccCardManager.RESET_OPTION_DELETE_FIELD_LOADED_TEST_PROFILES or
                EuiccCardManager.RESET_OPTION_RESET_DEFAULT_SMDP_ADDRESS
    }
}

// Thrown when an operation is refused because the target profile is
// policy-protected (PPR1/PPR2) or a Provisioning-class profile such as the
// factory satellite-SOS bootstrap profile. run_card_op maps it to a failure
// result so the framework/UI reports the operation did not succeed.
class ProfileProtectedException(operation: String, iccid: String) :
    RuntimeException("Refused to $operation policy-protected profile $iccid")
