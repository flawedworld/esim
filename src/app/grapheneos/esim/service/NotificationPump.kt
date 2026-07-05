package app.grapheneos.esim.service

import android.content.Context
import android.telephony.euicc.EuiccNotification
import android.util.Log
import app.grapheneos.esim.card.EuiccCardClient
import app.grapheneos.esim.card.EuiccCardException
import app.grapheneos.esim.data.EuiccSlotEnumerator
import app.grapheneos.esim.rsp.EsNineClient
import app.grapheneos.esim.rsp.EsNineException
import app.grapheneos.esim.rsp.PendingNotification

// SGP.22 §3.5 / §5.7.10 pending-notification dispatcher.
//
// After every profile lifecycle event (install/enable/disable/delete)
// the eUICC produces a *signed* PendingNotification and stores it in
// its EID-local list. The LPA must POST each notification to the
// targetAddr URL the eUICC wrote into it (the SM-DP+ that issued the
// profile, or the carrier-configured notification endpoint), then ask
// the eUICC to remove the acked notification from the queue.
//
// The pump is idempotent — the eUICC will hand us the same notification
// again on the next pass if we leave it in the queue, so partial
// failures heal automatically when we run again.
//
// Also fired on BOOT_COMPLETED so notifications that failed to deliver
// while the device was offline are retried.

class NotificationPump(
    private val card_client: EuiccCardClient,
    private val es9_client: EsNineClient,
) {

    /** Drain the notification queue for [event_filter] on [card_id]. */
    suspend fun drain(
        card_id: String,
        event_filter: Int = EuiccNotification.ALL_EVENTS,
    ): DrainResult {
        val notifications = try {
            // retrieve_notification_list returns notifications WITH the
            // signed data blobs we need to POST. list_notifications
            // returns metadata only, so we use the former.
            card_client.retrieve_notification_list(card_id, event_filter)
        } catch (e: EuiccCardException) {
            Log.w(TAG, "retrieve_notification_list failed (code=${e.result_code})", e)
            return DrainResult(0, 0, 0)
        }

        var dispatched = 0
        var removed = 0
        var failed = 0
        for (n in notifications) {
            val target = n.targetAddr
            val data = n.data
            if (target.isNullOrEmpty() || data == null || data.isEmpty()) {
                Log.w(TAG, "Skipping notification seq=${n.seq} with missing address/data")
                continue
            }
            val pending = PendingNotification(
                sequence_number = n.seq,
                notification_address = target,
                der = data,
            )
            try {
                es9_client.handle_notification(target, pending)
                dispatched++
            } catch (e: EsNineException) {
                // Network/SM-DP+ unavailable — leave it in the queue;
                // BootCompletedReceiver will try again next boot.
                Log.i(TAG, "handle_notification(seq=${n.seq}) deferred: ${e.message}")
                failed++
                continue
            } catch (e: Exception) {
                Log.w(TAG, "handle_notification(seq=${n.seq}) failed", e)
                failed++
                continue
            }
            try {
                card_client.remove_notification_from_list(card_id, n.seq)
                removed++
            } catch (e: EuiccCardException) {
                Log.w(TAG, "remove_notification_from_list(seq=${n.seq}) failed", e)
            }
        }
        Log.i(TAG, "drain card=$card_id dispatched=$dispatched removed=$removed failed=$failed")
        return DrainResult(dispatched, removed, failed)
    }

    /** Drain across every internal eUICC the device exposes. */
    suspend fun drain_all(context: Context): DrainResult {
        var totals = DrainResult(0, 0, 0)
        for (slot in EuiccSlotEnumerator.list(context)) {
            val r = drain(slot.card_id_string)
            totals = DrainResult(
                totals.dispatched + r.dispatched,
                totals.removed + r.removed,
                totals.failed + r.failed,
            )
        }
        return totals
    }

    private companion object {
        const val TAG = "eSIM/NotificationPump"
    }
}

data class DrainResult(val dispatched: Int, val removed: Int, val failed: Int)
