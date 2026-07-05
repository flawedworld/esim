package app.grapheneos.esim.rsp

import org.bouncycastle.asn1.ASN1OctetString
import org.bouncycastle.asn1.ASN1Primitive
import org.bouncycastle.asn1.ASN1Sequence
import org.bouncycastle.asn1.ASN1String
import org.bouncycastle.asn1.ASN1TaggedObject
import org.bouncycastle.asn1.DERUTF8String

// Typed wrappers around the SGP.22 messages crossing the LPA boundary.
// The LPA's contract is "shuttle blobs between the eUICC and the SM-DP+";
// these classes carry the wire bytes plus the few extracted fields we
// actually act on (transactionId, pendingNotification address, etc.).

// ---- inputs we send to the SM-DP+ ----------------------------------

@JvmInline
value class EuiccChallenge(val bytes: ByteArray)

@JvmInline
value class EuiccInfo1(val der: ByteArray)

@JvmInline
value class AuthenticateServerResponse(val der: ByteArray) {
    val transaction_id: ByteArray get() = extract_transaction_id(der)
}

@JvmInline
value class PrepareDownloadResponse(val der: ByteArray)

// ---- outputs we receive from the SM-DP+ ----------------------------

data class InitiateAuthenticationResponse(
    val transaction_id: String,
    val server_signed_1: ByteArray,
    val server_signature_1: ByteArray,
    val euicc_ci_pk_id_to_be_used: ByteArray,
    val server_certificate: ByteArray,
)

// SGP.22 §5.7.13 ServerSigned1 — first field of the
// AuthenticateServerRequest payload signed by the SM-DP+. The LPA must
// verify that ServerSigned1.serverAddress equals the FQDN we POSTed to,
// otherwise the SM-DP+ could redirect to a different domain after the
// TLS handshake (SGP.22 §3.1.2, defence in depth — the eUICC also
// enforces the same check).
//
//   ServerSigned1 ::= SEQUENCE {
//       transactionId       [0] OCTET STRING,
//       euiccChallenge      [1] OCTET STRING,
//       serverAddress       [3] UTF8String,    -- the FQDN
//       serverChallenge     [4] OCTET STRING
//   }
//
// Some SM-DP+ implementations emit the inner fields untagged (as a flat
// SEQUENCE of OCTET STRING / UTF8String / OCTET STRING / OCTET STRING)
// while others wrap each field in [n] IMPLICIT tags. The parser below
// accepts both forms.

// SGP.22 §5.7.3 EuiccInfo1 — primarily used for the SVN (eUICC SGP.22
// version) which the LPA exposes to Settings as the "OS version".
//
//   EuiccInfo1 ::= [32] SEQUENCE {
//       svn   [2] OCTET STRING (SIZE(3)),    -- major.minor.rev
//       ...
//   }

object EuiccInfoParser {

    /** Returns "major.minor.rev" or null if the SVN could not be decoded. */
    fun extract_svn(euicc_info_1_der: ByteArray): String? {
        return try {
            val seq = unwrap_to_sequence(Asn1.decode(euicc_info_1_der)) ?: return null
            // SVN is the first OCTET STRING (SIZE(3)) child of the
            // sequence — the [2] context tag may or may not survive
            // BouncyCastle's decode depending on explicit/implicit
            // tagging the issuer used. Match on length 3 instead.
            for (child in seq.objects) {
                val octets = unwrap_to_octets(child as ASN1Primitive) ?: continue
                if (octets.size != 3) continue
                return "${octets[0].toInt() and 0xFF}." +
                    "${octets[1].toInt() and 0xFF}." +
                    "${octets[2].toInt() and 0xFF}"
            }
            null
        } catch (e: Exception) {
            null
        }
    }
}

// ---- shared ASN.1 traversal helpers ----

private fun unwrap_to_sequence(p: org.bouncycastle.asn1.ASN1Primitive): ASN1Sequence? {
    return when (p) {
        is ASN1Sequence -> p
        is ASN1TaggedObject -> {
            // DERTaggedObject explicitly wrapping a SEQUENCE.
            val inner = p.baseObject.toASN1Primitive()
            unwrap_to_sequence(inner)
        }
        // BouncyCastle exposes APPLICATION-class tags via DLApplicationSpecific
        // pre-1.79 and via ASN1TaggedObject (with tag class APPLICATION) in
        // 1.79+. We catch both by sniffing for a getObject()/getBaseObject()
        // method via the ASN1TaggedObject branch above; older shape needs a
        // string-based fallback.
        else -> {
            try {
                val inner_field = p.javaClass.getMethod("getObject").invoke(p)
                    as? org.bouncycastle.asn1.ASN1Encodable
                inner_field?.toASN1Primitive()?.let(::unwrap_to_sequence)
            } catch (_: Exception) {
                null
            }
        }
    }
}

private fun unwrap_to_octets(p: org.bouncycastle.asn1.ASN1Primitive): ByteArray? {
    return when (p) {
        is ASN1OctetString -> p.octets
        is ASN1TaggedObject -> {
            val inner = p.baseObject.toASN1Primitive()
            unwrap_to_octets(inner)
        }
        else -> null
    }
}

private fun unwrap_to_utf8(p: org.bouncycastle.asn1.ASN1Primitive): String? {
    return when (p) {
        is DERUTF8String -> p.string
        is ASN1String -> p.string
        is ASN1TaggedObject -> {
            val inner = p.baseObject.toASN1Primitive()
            unwrap_to_utf8(inner)
        }
        else -> null
    }
}

@JvmInline
value class ServerSigned1(val der: ByteArray) {

    val server_address: String get() {
        val seq = unwrap_to_sequence(Asn1.decode(der))
            ?: error("ServerSigned1 is not a SEQUENCE")
        // SGP.22 §5.7.13 numbers serverAddress as [3] within ServerSigned1.
        // Require exactly that tag and fail CLOSED: this value feeds the
        // §3.1.2 mandatory FQDN-match, so matching any other UTF8String
        // could let a malformed/hostile payload slip a different string
        // past the app-layer check. If the [3] field is absent or
        // malformed, throw — the caller aborts the download rather than
        // proceeding on a guessed address.
        for (child in seq.objects) {
            val p = child as org.bouncycastle.asn1.ASN1Primitive
            if (p is ASN1TaggedObject && p.tagNo == SERVER_ADDRESS_TAG) {
                return decode_implicit_utf8(p)
                    ?: error("ServerSigned1.serverAddress ([3]) is not UTF8String-shaped")
            }
        }
        error("ServerSigned1.serverAddress ([3]) not present")
    }

    private companion object {
        const val SERVER_ADDRESS_TAG = 3
    }
}

// Decodes a [n] IMPLICIT UTF8String — BouncyCastle returns the inner as
// DEROctetString (or DERUTF8String if explicit tagging was used). For
// implicit form we read the octets as a UTF-8 string.
private fun decode_implicit_utf8(p: ASN1TaggedObject): String? {
    val base = p.baseObject.toASN1Primitive()
    return when (base) {
        is DERUTF8String -> base.string
        is ASN1String -> base.string
        is ASN1OctetString -> base.octets.toString(Charsets.UTF_8)
        else -> null
    }
}

sealed class AuthenticateClientResponse {

    data class Profile(
        val transaction_id: String,
        val smdp_signed_2: ByteArray,
        val smdp_signature_2: ByteArray,
        val smdp_certificate: ByteArray,
        val confirmation_code_required: Boolean,
        val profile_metadata: ProfileMetadata?,
    ) : AuthenticateClientResponse()

    data class Discovery(
        val transaction_id: String,
        val event_entries: List<EventEntry>,
    ) : AuthenticateClientResponse()
}

data class EventEntry(
    val event_id: String,
    val rsp_server_address: String,
)

data class ProfileMetadata(
    val iccid: String?,
    val service_provider_name: String?,
    val profile_name: String?,
    val icon: ByteArray?,
)

@JvmInline
value class BoundProfilePackage(val der: ByteArray)

// ---- notifications that survive into the pending-notification queue --

data class PendingNotification(
    val sequence_number: Int,
    val notification_address: String,
    val der: ByteArray,
)

// ---- helpers --------------------------------------------------------

private const val TRANSACTION_ID_TAG = 0

// SGP.22 (§5.7.13 etc.): transactionId is the [0]-tagged OCTET STRING in
// these structures (TransactionId ::= OCTET STRING (SIZE(1..16))). Match
// that tag SPECIFICALLY rather than "first OCTET STRING anywhere" — other
// fields (euiccChallenge, serverChallenge) are also OCTET STRINGs, so a
// tag-agnostic scan could return the wrong value, which then flows into
// authenticateClient / cancelSession / the confirmation-code hash.
private fun extract_transaction_id(der: ByteArray): ByteArray {
    val seq = Asn1.as_sequence(Asn1.decode(der))
    // The response may be the bare SEQUENCE or wrapped in an outer tagged
    // object; search this level and one level of nested SEQUENCE for the
    // [0]-tagged transactionId.
    find_tagged_octets(seq, TRANSACTION_ID_TAG)?.let { return it }
    for (child in seq.objects) {
        val inner = (child as? ASN1TaggedObject)?.let { Asn1.untag(it) }
        if (inner is ASN1Sequence) {
            find_tagged_octets(inner, TRANSACTION_ID_TAG)?.let { return it }
        }
    }
    error("transactionId ([0]) not found in AuthenticateServerResponse")
}

// Return the octets of the [tag]-tagged OCTET STRING directly under [seq],
// or null if absent. ASN1OctetString.getInstance(tagged, explicit=false)
// resolves both implicit and explicit context-tagged OCTET STRINGs.
private fun find_tagged_octets(seq: ASN1Sequence, tag: Int): ByteArray? {
    for (child in seq.objects) {
        if (child is ASN1TaggedObject && Asn1.tag_number(child) == tag) {
            return runCatching {
                org.bouncycastle.asn1.ASN1OctetString.getInstance(child, false).octets
            }.getOrNull()
        }
    }
    return null
}
