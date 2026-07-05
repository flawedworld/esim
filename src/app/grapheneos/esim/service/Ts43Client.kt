package app.grapheneos.esim.service

import android.content.Context
import android.util.Log
import com.android.libraries.entitlement.EsimOdsaOperation
import com.android.libraries.entitlement.Ts43Authentication
import com.android.libraries.entitlement.Ts43Operation
import com.android.libraries.entitlement.odsa.ManageSubscriptionOperation.ManageSubscriptionRequest
import com.android.libraries.entitlement.odsa.ManageSubscriptionOperation.ManageSubscriptionResponse
import com.android.libraries.entitlement.utils.Ts43Constants
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// TS.43 carrier-entitlement (ODSA) client, wrapping AOSP's in-tree
// service-entitlement library (frameworks/libs/service_entitlement).
//
// PRIVACY NOTE: TS.43 authenticates THIS device's SIM to the carrier's
// entitlement server over EAP-AKA (Ts43Authentication.getAuthToken uses
// the modem/SIM). That is the carrier authenticating their own
// subscriber — inherent to the protocol — but it does send SIM identity
// to the entitlement server, so this path only runs on an explicit,
// user-initiated carrier-provisioning action, never automatically.
//
// The ODSA manageSubscription call returns one of:
//   * Download  — an activation code / SM-DP+ to feed the normal SGP.22
//                 download flow (ProfileDownloadTransaction).
//   * Websheet  — a carrier portal URL to open in the isolated
//                 CarrierPortalActivity WebView (§13.1).
//   * Done / Dismiss / Error — terminal, no further action.
class Ts43Client(private val context: Context) {

    sealed class OdsaResult {
        // Carrier handed back a profile to download directly.
        data class Download(
            val activation_code: String?,
            val smdp_addresses: List<String>,
            val iccid: String?,
        ) : OdsaResult()

        // Carrier wants the user to complete a web flow first.
        data class Websheet(
            val url: String,
            val user_data: String?,
        ) : OdsaResult()

        data object Done : OdsaResult()
        data class Failed(val message: String) : OdsaResult()
    }

    /**
     * Run the TS.43 ODSA "manage subscription" operation against the
     * carrier's entitlement server to provision an eSIM on [slot_index].
     *
     * @param entitlement_server the carrier's TS.43 entitlement server URL.
     * @param eid the target eUICC's EID (sent to the carrier as the
     *   terminal EID per TS.43 — required by the protocol).
     */
    suspend fun manage_subscription(
        entitlement_server: URL,
        slot_index: Int,
        eid: String,
    ): OdsaResult = withContext(Dispatchers.IO) {
        try {
            // 1. EAP-AKA auth to obtain the TS.43 token for this SIM.
            val auth = Ts43Authentication(context, entitlement_server, ENTITLEMENT_VERSION)
            val token = auth.getAuthToken(
                slot_index,
                Ts43Constants.APP_ODSA_PRIMARY,
                APP_NAME,
                APP_VERSION,
                null, // default Accept content type
            )

            // 2. Build the ODSA operation bound to that token/slot.
            val operation = Ts43Operation.builder()
                .setContext(context)
                .setEntitlementServerAddress(entitlement_server)
                .setEntitlementVersion(ENTITLEMENT_VERSION)
                .setSlotIndex(slot_index)
                .setInitialAuthToken(token.token())
                .setAppName(APP_NAME)
                .setAppVersion(APP_VERSION)
                .build()

            // 3. Request subscription management for this eUICC.
            val request = ManageSubscriptionRequest.builder()
                .setAppId(Ts43Constants.APP_ODSA_PRIMARY)
                .setOperationType(EsimOdsaOperation.OPERATION_TYPE_SUBSCRIBE)
                .setTerminalEid(eid)
                .build()

            val response = operation.manageSubscription(request)
            map_response(response)
        } catch (e: Exception) {
            Log.w(TAG, "TS.43 manageSubscription failed", e)
            OdsaResult.Failed(e.message ?: "TS.43 entitlement error")
        }
    }

    private fun map_response(response: ManageSubscriptionResponse): OdsaResult =
        when (response.subscriptionResult()) {
            ManageSubscriptionResponse.SUBSCRIPTION_RESULT_DOWNLOAD_PROFILE -> {
                val dl = response.downloadInfo()
                if (dl == null) {
                    OdsaResult.Failed("carrier returned DOWNLOAD_PROFILE with no download info")
                } else {
                    OdsaResult.Download(
                        activation_code = dl.profileActivationCode(),
                        smdp_addresses = dl.profileSmdpAddresses(),
                        iccid = dl.profileIccid(),
                    )
                }
            }
            ManageSubscriptionResponse.SUBSCRIPTION_RESULT_CONTINUE_TO_WEBSHEET -> {
                val url = response.subscriptionServiceUrl()
                if (url == null) {
                    OdsaResult.Failed("carrier returned CONTINUE_TO_WEBSHEET with no URL")
                } else {
                    OdsaResult.Websheet(url.toString(), response.subscriptionServiceUserData())
                }
            }
            ManageSubscriptionResponse.SUBSCRIPTION_RESULT_DONE -> OdsaResult.Done
            ManageSubscriptionResponse.SUBSCRIPTION_RESULT_DISMISS -> OdsaResult.Done
            else -> OdsaResult.Failed(
                "carrier subscriptionResult=${response.subscriptionResult()} not actionable",
            )
        }

    private companion object {
        const val TAG = "eSIM/Ts43Client"
        const val ENTITLEMENT_VERSION = "2.0"
        const val APP_NAME = "GrapheneOS eSIM"
        const val APP_VERSION = "1"
    }
}
