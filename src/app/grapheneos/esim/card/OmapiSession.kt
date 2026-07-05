package app.grapheneos.esim.card

import android.content.Context
import android.se.omapi.Channel
import android.se.omapi.Reader
import android.se.omapi.SEService
import android.se.omapi.Session
import android.util.Log
import java.io.Closeable
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

// Thin coroutine wrapper around android.se.omapi for talking to the
// eUICC's ISD-R applet directly (GSMA SGP.22 §5.7). This is the only
// public-API path that lets a bound LPA drive the eUICC without
// recursing through EuiccCardManager → EuiccCardController back to us.
//
// Reader naming on Android (per OMAPI v3 + AOSP):
//   * "eSE<N>"  — embedded eUICC, internal NFC-attached secure element
//   * "SIM<N>"  — UICC slot (pSIM or removable eUICC)
// Many devices expose the integrated eUICC under "SIM1", with the ISD-R
// AID accessible after a logical-channel open.
//
// ISD-R AID per SGP.22 §7.1.1:
//   A0 00 00 05 59 10 10 FF FF FF FF 89 00 00 01 00

object IsdrAid {
    val BYTES: ByteArray = byteArrayOf(
        0xA0.toByte(), 0x00, 0x00, 0x05, 0x59, 0x10, 0x10,
        0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(),
        0x89.toByte(), 0x00, 0x00, 0x01, 0x00,
    )
}

class OmapiException(message: String, cause: Throwable? = null) : RuntimeException(message, cause)

/**
 * Holds an open OMAPI logical channel to the ISD-R AID. Single-shot:
 * create, transmit one or more APDUs, close. Concurrent access is
 * safe within one channel because OMAPI serialises transmit() calls
 * on the SE side.
 */
class OmapiChannel internal constructor(
    private val service: SEService,
    private val session: Session,
    private val channel: Channel,
) : Closeable {

    /** Encoded select-response from when the AID was selected. */
    val select_response: ByteArray get() = channel.selectResponse ?: ByteArray(0)

    /** Send a command APDU and return the response APDU (data + SW1SW2). */
    fun transmit(apdu: ByteArray): ByteArray {
        if (!channel.isOpen) throw OmapiException("OMAPI channel closed")
        return try {
            channel.transmit(apdu)
        } catch (e: Exception) {
            throw OmapiException("APDU transmit failed", e)
        }
    }

    override fun close() {
        // Per OMAPI semantics, closing the session closes its channels
        // and any open select. The SEService stays connected so the
        // next channel open is fast.
        runCatching { channel.close() }
        runCatching { session.close() }
    }
}

class OmapiSession private constructor(
    private val service: SEService,
    private val executor: java.util.concurrent.ExecutorService,
) : Closeable {

    /**
     * Open a logical channel to the ISD-R AID on the first eUICC
     * reader the device exposes. Throws [OmapiException] if no eUICC
     * is present or the channel cannot be opened.
     */
    fun open_isdr_channel(): OmapiChannel {
        val readers = service.readers
        // Prefer the embedded eUICC. The integrated eUICC reports as
        // "SIM1" on many devices; some use "eSE1". We pick the first
        // reader that has an SE present; SGP.22's ISD-R AID only responds
        // on the eUICC, so non-eUICC readers fail openLogicalChannel below
        // and we move on.
        val candidates = readers
            .filter { it.isSecureElementPresent }
            .sortedWith(reader_priority)
        if (candidates.isEmpty()) {
            throw OmapiException("No secure-element readers present")
        }
        var last_failure: Throwable? = null
        for (reader in candidates) {
            try {
                val session = reader.openSession()
                val channel = session.openLogicalChannel(IsdrAid.BYTES)
                    ?: throw OmapiException(
                        "openLogicalChannel returned null for ${reader.name}; " +
                            "ISD-R may be inaccessible on this reader",
                    )
                Log.i(TAG, "ISD-R channel opened on reader ${reader.name}")
                return OmapiChannel(service, session, channel)
            } catch (e: Exception) {
                Log.d(TAG, "Reader ${reader.name} did not accept ISD-R select: ${e.message}")
                last_failure = e
            }
        }
        throw OmapiException(
            "No reader accepted the ISD-R AID select",
            last_failure,
        )
    }

    override fun close() {
        runCatching { service.shutdown() }
        // Shut down the SEService callback executor too — otherwise its
        // daemon thread leaks on every connect()/close() cycle (the
        // success path never went through invokeOnCancellation).
        runCatching { executor.shutdown() }
    }

    companion object {
        private const val TAG = "eSIM/OmapiSession"

        // Embedded readers (eSE) over SIM-slot readers; among SIM
        // readers, lower index first. Ordering only matters when
        // multiple eUICCs are present.
        private val reader_priority = Comparator<Reader> { a, b ->
            val a_score = score(a.name)
            val b_score = score(b.name)
            a_score.compareTo(b_score)
        }

        private fun score(name: String): Int = when {
            name.startsWith("eSE") -> 0
            name.startsWith("SIM") -> 10
            else -> 100
        }

        /**
         * Connect to SEService and resolve once the connection is
         * established. The SEService callback is dispatched on a
         * single-thread executor we own so we can wait for it from a
         * coroutine without spinning up a Looper.
         */
        suspend fun connect(context: Context): OmapiSession {
            val executor = Executors.newSingleThreadExecutor { r ->
                Thread(r, "omapi-connect").apply { isDaemon = true }
            }
            return suspendCancellableCoroutine { cont ->
                lateinit var service: SEService
                service = SEService(context.applicationContext, executor) {
                    if (cont.isActive) {
                        cont.resume(OmapiSession(service, executor))
                    }
                }
                cont.invokeOnCancellation {
                    runCatching { service.shutdown() }
                    runCatching { executor.shutdown() }
                }
            }
        }
    }
}
