package app.grapheneos.esim.service

import android.content.Context
import org.json.JSONObject
import java.io.File

// Per-transaction session state, persisted under
// filesDir/sessions/<txnId>.json. Each download writes a snapshot on
// every state transition so process death does not strand the eUICC
// half-way through SGP.22's two-phase commit.

data class SessionSnapshot(
    val transaction_id: String,
    val state: String,
    val smdp_fqdn: String,
    val matching_id: String?,
    val confirmation_code_required: Boolean,
    val card_id: String,
    val slot_id: Int,
)

class SessionStore(context: Context) {

    private val dir: File = File(context.filesDir, "sessions").apply { mkdirs() }

    fun save(snapshot: SessionSnapshot) {
        val json = JSONObject().apply {
            put("transactionId", snapshot.transaction_id)
            put("state", snapshot.state)
            put("smdpFqdn", snapshot.smdp_fqdn)
            put("matchingId", snapshot.matching_id ?: JSONObject.NULL)
            put("confirmationCodeRequired", snapshot.confirmation_code_required)
            put("cardId", snapshot.card_id)
            put("slotId", snapshot.slot_id)
        }
        File(dir, "${snapshot.transaction_id}.json").writeText(json.toString())
    }

    fun load(transaction_id: String): SessionSnapshot? {
        val file = File(dir, "$transaction_id.json")
        if (!file.exists()) return null
        val json = JSONObject(file.readText())
        return SessionSnapshot(
            transaction_id = json.getString("transactionId"),
            state = json.getString("state"),
            smdp_fqdn = json.getString("smdpFqdn"),
            matching_id = json.optString("matchingId").takeIf { it.isNotEmpty() && it != "null" },
            confirmation_code_required = json.getBoolean("confirmationCodeRequired"),
            card_id = json.getString("cardId"),
            slot_id = json.getInt("slotId"),
        )
    }

    fun clear(transaction_id: String) {
        File(dir, "$transaction_id.json").delete()
    }

    fun list(): List<SessionSnapshot> =
        dir.listFiles { f -> f.extension == "json" }
            ?.mapNotNull { runCatching { load(it.nameWithoutExtension) }.getOrNull() }
            ?: emptyList()
}
