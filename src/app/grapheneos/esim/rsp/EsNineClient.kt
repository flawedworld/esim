package app.grapheneos.esim.rsp

import android.content.Context
import android.util.Base64
import app.grapheneos.esim.Constants
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

// Implements the five ES9+ JSON-over-HTTPS POSTs defined by SGP.22:
//   initiateAuthentication, authenticateClient, getBoundProfilePackage,
//   cancelSession, handleNotification.
//
// The client only knows about the wire format — the eUICC builds the
// signed payloads on its side (authenticate_server_response et al.) and
// we just relay base64 blobs.

class EsNineClient(
    private val ssl_context: SSLContext,
    private val connect_timeout_ms: Int = 30_000,
    private val read_timeout_ms: Int = 60_000,
    // Hardcoded retry policy; tunable via a future RetryPolicy data class
    // if/when product needs differ.
    private val max_attempts: Int = 3,
    private val base_backoff_ms: Long = 1_000,
    private val max_backoff_ms: Long = 30_000,
) {

    suspend fun initiate_authentication(
        smdp_fqdn: String,
        euicc_challenge: EuiccChallenge,
        euicc_info_1: EuiccInfo1,
    ): InitiateAuthenticationResponse = withContext(Dispatchers.IO) {
        val request = JSONObject().apply {
            put("smdpAddress", smdp_fqdn)
            put("euiccChallenge", base64(euicc_challenge.bytes))
            put("euiccInfo1", base64(euicc_info_1.der))
        }
        val response = post(smdp_fqdn, "initiateAuthentication", request)
        InitiateAuthenticationResponse(
            transaction_id = response.getString("transactionId"),
            server_signed_1 = unbase64(response.getString("serverSigned1")),
            server_signature_1 = unbase64(response.getString("serverSignature1")),
            euicc_ci_pk_id_to_be_used = unbase64(response.getString("euiccCiPKIdToBeUsed")),
            server_certificate = unbase64(response.getString("serverCertificate")),
        )
    }

    suspend fun authenticate_client(
        smdp_fqdn: String,
        transaction_id: String,
        authenticate_server_response: AuthenticateServerResponse,
    ): AuthenticateClientResponse = withContext(Dispatchers.IO) {
        val request = JSONObject().apply {
            put("transactionId", transaction_id)
            put("authenticateServerResponse", base64(authenticate_server_response.der))
        }
        val response = post(smdp_fqdn, "authenticateClient", request)
        if (response.has("eventEntries")) {
            val entries = response.getJSONArray("eventEntries").to_event_entries()
            AuthenticateClientResponse.Discovery(
                transaction_id = response.getString("transactionId"),
                event_entries = entries,
            )
        } else {
            AuthenticateClientResponse.Profile(
                transaction_id = response.getString("transactionId"),
                smdp_signed_2 = unbase64(response.getString("smdpSigned2")),
                smdp_signature_2 = unbase64(response.getString("smdpSignature2")),
                smdp_certificate = unbase64(response.getString("smdpCertificate")),
                confirmation_code_required =
                    response.optBoolean("ccRequiredFlag", false),
                profile_metadata = response.opt("profileMetadata")?.let {
                    parse_metadata(it as JSONObject)
                },
            )
        }
    }

    suspend fun get_bound_profile_package(
        smdp_fqdn: String,
        transaction_id: String,
        prepare_download_response: PrepareDownloadResponse,
    ): BoundProfilePackage = withContext(Dispatchers.IO) {
        val request = JSONObject().apply {
            put("transactionId", transaction_id)
            put("prepareDownloadResponse", base64(prepare_download_response.der))
        }
        val response = post(smdp_fqdn, "getBoundProfilePackage", request)
        BoundProfilePackage(unbase64(response.getString("boundProfilePackage")))
    }

    suspend fun cancel_session(
        smdp_fqdn: String,
        transaction_id: String,
        cancel_session_response: ByteArray,
    ): Unit = withContext(Dispatchers.IO) {
        val request = JSONObject().apply {
            put("transactionId", transaction_id)
            put("cancelSessionResponse", base64(cancel_session_response))
        }
        post(smdp_fqdn, "cancelSession", request)
    }

    suspend fun handle_notification(
        target_fqdn: String,
        pending_notification: PendingNotification,
    ): Unit = withContext(Dispatchers.IO) {
        val request = JSONObject().apply {
            put("pendingNotification", base64(pending_notification.der))
        }
        post(target_fqdn, "handleNotification", request)
    }

    // ---- internal ----

    private suspend fun post(
        smdp_fqdn: String,
        function_name: String,
        body: JSONObject,
    ): JSONObject {
        // Retry only on transient transport failures (network drops,
        // 5xx, 429, 408), AND only for idempotent functions. 4xx client
        // errors and SGP.22 status errors are never retried; neither are
        // the state-mutating one-shot functions (authenticateClient,
        // getBoundProfilePackage) — a 5xx there may follow a request the
        // SM-DP+ already processed (binding the BPP / advancing the
        // transaction), so a retry would fail with "wrong state" or waste
        // the single BPP. See is_idempotent().
        val idempotent = is_idempotent(function_name)
        var attempt = 0
        var last_failure: EsNineException? = null
        while (attempt < max_attempts) {
            try {
                return post_once(smdp_fqdn, function_name, body)
            } catch (e: EsNineException) {
                if (!idempotent || !is_retryable(e) || attempt == max_attempts - 1) {
                    throw e
                }
                last_failure = e
            }
            val backoff = (base_backoff_ms shl attempt).coerceAtMost(max_backoff_ms)
            delay(backoff)
            attempt++
        }
        throw last_failure ?: EsNineException(-1, "ES9+ retry loop exhausted")
    }

    private fun post_once(
        smdp_fqdn: String,
        function_name: String,
        body: JSONObject,
    ): JSONObject {
        val url = URL(Constants.es9plus_url(smdp_fqdn, function_name))
        val conn = (url.openConnection() as HttpsURLConnection).apply {
            sslSocketFactory = ssl_context.socketFactory
            requestMethod = "POST"
            connectTimeout = connect_timeout_ms
            readTimeout = read_timeout_ms
            doOutput = true
            doInput = true
            setRequestProperty("Content-Type", "application/json;charset=UTF-8")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", Constants.USER_AGENT)
            setRequestProperty(Constants.ADMIN_PROTOCOL_HEADER, Constants.ADMIN_PROTOCOL_VALUE)
        }
        return try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = BufferedReader(InputStreamReader(stream, Charsets.UTF_8))
                .use { it.readText() }
            if (code !in 200..299) {
                throw EsNineException(code, "HTTP $code: $text")
            }
            val parsed = JSONObject(text)
            verify_status(parsed)
            parsed
        } catch (e: IOException) {
            throw EsNineException(-1, e.message ?: "ES9+ I/O error", e)
        } finally {
            conn.disconnect()
        }
    }

    // Which ES9+ functions are safe to auto-retry. initiateAuthentication
    // starts a fresh transaction each time; cancelSession and
    // handleNotification are idempotent at the SM-DP+ (SGP.22 designs
    // notifications to be re-deliverable). authenticateClient and
    // getBoundProfilePackage mutate one-shot per-transaction state and are
    // NOT retried.
    private fun is_idempotent(function_name: String): Boolean = when (function_name) {
        "initiateAuthentication", "cancelSession", "handleNotification" -> true
        else -> false
    }

    private fun is_retryable(e: EsNineException): Boolean {
        // SGP.22 status errors mean the server side has already
        // observed our request; do not retry.
        if (e.status != null) return false
        return when (e.http_code) {
            -1 -> true                  // I/O / DNS / TLS — pre-response
            408, 429 -> true            // server explicitly says "again later"
            in 500..599 -> true         // server-side bugs
            else -> false
        }
    }

    private fun verify_status(response: JSONObject) {
        val parsed = EsNineStatus.parse(response) ?: return
        if (parsed.is_success) return
        throw EsNineException(
            http_code = 200,
            message = format_status_message(parsed),
            status = parsed,
        )
    }

    private fun format_status_message(status: EsNineStatus): String {
        val typed = status.to_typed_code()
        val subject_label = "subject=${status.subject_code} reason=${status.reason_code}"
        val identity = status.subject_identifier?.let { " id=$it" }.orEmpty()
        val msg = status.message?.let { " — $it" }.orEmpty()
        return "ES9+ ${typed.javaClass.simpleName} ($subject_label)$identity$msg"
    }

    private fun parse_metadata(obj: JSONObject): ProfileMetadata = ProfileMetadata(
        iccid = obj.optString("iccid").takeIf { it.isNotEmpty() },
        service_provider_name = obj.optString("serviceProviderName").takeIf { it.isNotEmpty() },
        profile_name = obj.optString("profileName").takeIf { it.isNotEmpty() },
        icon = obj.optString("icon").takeIf { it.isNotEmpty() }?.let(::unbase64),
    )

    private fun JSONArray.to_event_entries(): List<EventEntry> {
        val out = ArrayList<EventEntry>(length())
        for (index in 0 until length()) {
            val entry = getJSONObject(index)
            out += EventEntry(
                event_id = entry.getString("eventId"),
                rsp_server_address = entry.getString("rspServerAddress"),
            )
        }
        return out
    }

    private fun base64(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun unbase64(s: String): ByteArray =
        Base64.decode(s, Base64.NO_WRAP)

    companion object {
        fun from(context: Context): EsNineClient =
            EsNineClient(PinningTrustManager.create_ssl_context(context))
    }
}

class EsNineException(
    val http_code: Int,
    message: String,
    cause: Throwable? = null,
    val status: EsNineStatus? = null,
) : RuntimeException(message, cause) {

    val typed_code: EsNineStatusCode? get() = status?.to_typed_code()
}
