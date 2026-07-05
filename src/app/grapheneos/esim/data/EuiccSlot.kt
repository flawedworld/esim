package app.grapheneos.esim.data

import android.content.Context
import android.telephony.TelephonyManager
import android.telephony.UiccCardInfo
import android.telephony.euicc.EuiccManager
import android.util.Log

// Abstraction over physical eUICC slots (internal and removable eUICCs).

sealed class EuiccSlot {
    abstract val card_id: Int
    abstract val card_id_string: String
    abstract val slot_index: Int

    data class Internal(
        override val card_id: Int,
        override val card_id_string: String,
        override val slot_index: Int,
    ) : EuiccSlot()

    data class Removable(
        override val card_id: Int,
        override val card_id_string: String,
        override val slot_index: Int,
    ) : EuiccSlot()
}

object EuiccSlotEnumerator {

    private const val TAG = "eSIM/EuiccSlotEnumerator"

    private const val UNSUPPORTED_CARD_ID = -1

    fun list(context: Context): List<EuiccSlot> {
        val tm = context.getSystemService(TelephonyManager::class.java) ?: return emptyList()

        // DSDS/multi-SIM awareness (SGP.22 §12.1): log how many modems the
        // device supports / has active (getActiveModemCount /
        // getSupportedModemCount) alongside the discovered eUICC slots.
        runCatching {
            Log.i(TAG, "modems active=${tm.activeModemCount} supported=${tm.supportedModemCount}")
        }

        val from_uicc = tm.uiccCardsInfo
            .filter { it.isEuicc && it.cardId >= 0 }
            .map { it.to_slot() }

        if (from_uicc.isNotEmpty()) return from_uicc

        // Fallback: when getUiccCardsInfo() reports nothing usable,
        // ask EuiccManager for the EID directly. UiccController's
        // getUiccSlotForCardId() looks up slots by EID (or ICCID),
        // not by integer cardId — passing a stringified integer here
        // would cause UiccSlot lookups to fail with -1.
        val em = context.getSystemService(EuiccManager::class.java)
        val default_card_id = try {
            tm.cardIdForDefaultEuicc
        } catch (e: Exception) {
            Log.w(TAG, "getCardIdForDefaultEuicc failed", e)
            UNSUPPORTED_CARD_ID
        }
        val eid = try {
            em?.eid
        } catch (e: Exception) {
            Log.w(TAG, "EuiccManager.getEid failed", e)
            null
        }
        if (!eid.isNullOrBlank()) {
            return listOf(
                EuiccSlot.Internal(
                    card_id = default_card_id.coerceAtLeast(0),
                    card_id_string = eid,
                    slot_index = 0,
                )
            )
        }
        Log.i(
            TAG,
            "no usable eUICC discoverable (defaultCardId=$default_card_id, eid=null)",
        )
        return emptyList()
    }

    private fun UiccCardInfo.to_slot(): EuiccSlot {
        // EID is the canonical identity; some BSPs return null until
        // the eUICC firmware reports it, in which case we fall back to
        // the integer cardId encoded as a string (the EuiccCardManager
        // accepts either form).
        val card_id_str = eid ?: cardId.toString()
        return if (isRemovable) {
            EuiccSlot.Removable(cardId, card_id_str, physicalSlotIndex)
        } else {
            EuiccSlot.Internal(cardId, card_id_str, physicalSlotIndex)
        }
    }
}
