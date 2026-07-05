package app.grapheneos.esim.ui

import android.content.Context
import android.net.Uri
import app.grapheneos.esim.data.EuiccSlotEnumerator

// Compose-navigation route constants. Kept separate from screen
// composables so the route surface is reviewable in isolation.

// Where to go after an activation code is obtained (scanned/typed/discovered):
// the slot picker on multi-eUICC devices, otherwise straight to download.
// Shared by MainActivity and ProvisionActivity so the branch isn't dupliated.
fun route_after_activation_code(context: Context, activation_code: String): String =
    if (EuiccSlotEnumerator.list(context).size > 1) {
        Routes.slot_picker(activation_code)
    } else {
        Routes.download(activation_code)
    }

object Routes {
    const val PROFILE_LIST = "profile_list"
    const val ADD_PROFILE = "add_profile"
    const val TRANSFER_INTRO = "transfer_intro"
    const val QR_SCAN = "qr_scan"
    const val MANUAL_ENTRY = "manual_entry?prefill={prefill}"
    const val SLOT_PICKER = "slot_picker/{activation_code}"
    const val DOWNLOAD = "download/{activation_code}?switch={switch}&slot={slot}"
    const val PROFILE_DETAILS = "profile_details/{iccid}"
    const val SMDS_DISCOVERY = "smds_discovery"
    const val CARRIER_ENTITLEMENT = "carrier_entitlement"

    fun manual_entry(prefill: String? = null): String {
        if (prefill == null) return "manual_entry"
        return "manual_entry?prefill=${Uri.encode(prefill)}"
    }

    fun download(
        activation_code: String,
        switch_after_download: Boolean = true,
        slot_index: Int? = null,
    ): String {
        val slot_part = slot_index?.let { "&slot=$it" }.orEmpty()
        return "download/${Uri.encode(activation_code)}?switch=$switch_after_download$slot_part"
    }

    fun slot_picker(activation_code: String): String =
        "slot_picker/${Uri.encode(activation_code)}"

    fun profile_details(iccid: String): String =
        "profile_details/${Uri.encode(iccid)}"
}
