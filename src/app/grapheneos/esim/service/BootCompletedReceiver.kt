package app.grapheneos.esim.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import app.grapheneos.esim.card.EuiccCardClient
import app.grapheneos.esim.rsp.EsNineClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

// SGP.22 mandates that the LPA retries any handleNotification calls
// that failed previously. On every boot we run a single drain pass
// across every internal eUICC; anything still undelivered stays in the
// eUICC's queue and we try again next boot.
//
// BroadcastReceiver runs synchronously on the main thread with a hard
// 10-second ANR budget — even goAsync() does NOT extend that. We hand
// off to a background coroutine immediately and let the broadcast
// finish; the framework treats the broadcast as completed once
// PendingResult.finish() is called. The actual drain runs in the
// background scope and is capped via withTimeoutOrNull so a wedged
// SM-DP+ or unresponsive eUICC at boot doesn't accumulate threads.

class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        // Only the unlocked-boot phase: the drain needs decrypted user
        // storage (session snapshots, TLS material), which is unavailable
        // during LOCKED_BOOT_COMPLETED.
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return

        // Keep the broadcast alive across the async drain: goAsync() lets
        // onReceive return while holding the process a while longer, and we
        // finish() only AFTER the drain (in the finally) so the work isn't
        // cut short by an immediate finish. The drain is time-boxed so we
        // never hold the PendingResult indefinitely.
        val pending = goAsync()
        scope.launch {
            try {
                withTimeoutOrNull(DRAIN_TIMEOUT_MS) {
                    val app_context = context.applicationContext
                    val card_client = EuiccCardClient.from(app_context)
                    val es9_client = EsNineClient.from(app_context)
                    val pump = NotificationPump(card_client, es9_client)
                    val drain_result = pump.drain_all(app_context)
                    Log.i(TAG, "Boot drain complete: $drain_result")

                    // SGP.22 §3.x: an eUICC session does not survive a
                    // power-cycle, so any session snapshot still on disk
                    // belongs to a transaction whose eUICC half is gone.
                    // Tell the SM-DP+ to drop those transactionIds so it
                    // stops reserving them, then clear the snapshots.
                    cleanup_stale_sessions(app_context, es9_client)
                } ?: Log.w(TAG, "Boot drain timed out after ${DRAIN_TIMEOUT_MS}ms")
            } catch (e: Exception) {
                Log.w(TAG, "Boot drain failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    private suspend fun cleanup_stale_sessions(
        context: android.content.Context,
        es9_client: EsNineClient,
    ) {
        val store = SessionStore(context)
        val sessions = store.list()
        if (sessions.isEmpty()) return
        Log.i(TAG, "Cleaning up ${sessions.size} stale session(s)")
        for (s in sessions) {
            try {
                // The eUICC-side cancel response is gone (the eUICC
                // forgot the session at power-down), so we POST a
                // bare-minimum cancel that just tells the SM-DP+ to
                // free the transaction.
                es9_client.cancel_session(s.smdp_fqdn, s.transaction_id, ByteArray(0))
            } catch (e: Exception) {
                Log.w(TAG, "cancel_session(${s.transaction_id}) failed (non-fatal)", e)
            } finally {
                store.clear(s.transaction_id)
            }
        }
    }

    private companion object {
        const val TAG = "eSIM/BootCompletedReceiver"
        const val DRAIN_TIMEOUT_MS = 30_000L

        // Survives across BroadcastReceiver instances. Boot intents
        // arrive once per boot so this scope handles a single drain
        // pass and does not need to be tied to a Service lifecycle.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
