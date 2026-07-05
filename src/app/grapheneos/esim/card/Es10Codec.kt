package app.grapheneos.esim.card

// ES10 APDU helpers per GSMA SGP.22 §5.7.
//
// The eUICC's ISD-R applet receives ES10 commands as STORE DATA
// (`CLA INS P1 P2` = `8x E2 91 00`) with the command body being a
// BER-TLV encoded payload (Annex H). The response body is also BER-TLV.
//
// Note: at the ISO-7816 layer a large response is delivered across a
// GET RESPONSE (`80 C0 00 00`) chain (SW=61 XX), but we drive the eUICC
// exclusively over `android.se.omapi` (see Es10Client/OmapiSession),
// whose Channel.transmit() performs that chaining internally and hands
// back the fully-assembled response ending in SW=9000. So this codec
// only ever sees complete responses and does not itself implement the
// 61 XX / 6C XX loop. (A raw ISO-7816/CCID transport would need one.)
//
// We keep an ES10 wire-format helper here rather than reuse our SGP.22
// Asn1.kt because the constraints differ:
//   * ES10 commands are always *one* outer TLV with a known tag
//     (BF 2E, BF 2D, etc.) — we can hand-encode rather than use
//     BouncyCastle's full ASN.1 builder.
//   * APDU framing requires precise byte-level control over Lc/Le and
//     P1/P2 chaining, which is awkward to express through a generic
//     encoder.
//
// Format reminder:
//   Tag:     1-2 bytes. Application-class constructed tags use
//            `BF XX` for two-byte tags (the SGP.22 default).
//   Length:  short form `0..127`, or long form `81 LL` / `82 LLLL`.
//   Value:   raw bytes.

object Es10Codec {

    // STORE DATA APDU framing for ES10 commands. The data block is
    // the BER-TLV-encoded command. P1=0x91 means "single block,
    // BER-TLV, response expected". We always emit extended-length APDUs
    // (case 4E), which is simpler than chaining via P1=0x11 +
    // P2=block-counter and is supported by the eUICCs we target over OMAPI.
    private const val CLA = 0x80.toByte()
    private const val INS_STORE_DATA = 0xE2.toByte()
    private const val P1_STORE_LAST = 0x91.toByte()
    private const val P2 = 0x00.toByte()

    // ES10 command tags we drive over OMAPI. Only the read-path commands
    // this codec actually issues are listed; the write/download command
    // set (enable/disable/delete/authenticateServer/prepareDownload/etc.)
    // goes through EuiccCardManager, not this codec, so those tags live
    // there, not here.
    object Tag {
        const val GET_PROFILES_INFO = 0xBF2DL          // ES10c GetProfilesInfo
        const val GET_EID = 0xBF3EL                    // ES10c GetEID
        const val GET_EUICC_CHALLENGE = 0xBF2EL        // ES10b GetEUICCChallenge
        const val GET_EUICC_INFO_1 = 0xBF20L           // ES10b GetEUICCInfo1
    }

    // Tag values that nest inside the ProfileInfo responses we parse.
    object InnerTag {
        const val ICCID = 0x5A
        const val PROFILE_NICKNAME = 0x90
        const val SERVICE_PROVIDER_NAME = 0x91
        const val PROFILE_NAME = 0x92
        const val PROFILE_STATE = 0x9F70
        const val PROFILE_CLASS = 0x95
    }

    // Build a STORE DATA APDU (extended length) carrying [tlv].
    fun build_store_data(tlv: ByteArray): ByteArray {
        val lc = tlv.size
        val out = ByteArray(7 + lc + 2) // header + Lc(3) + data + Le(2)
        out[0] = CLA
        out[1] = INS_STORE_DATA
        out[2] = P1_STORE_LAST
        out[3] = P2
        // Extended Lc: 00 LL LL
        out[4] = 0x00
        out[5] = (lc ushr 8 and 0xFF).toByte()
        out[6] = (lc and 0xFF).toByte()
        System.arraycopy(tlv, 0, out, 7, lc)
        // Extended Le: 00 00 = 65536
        out[7 + lc] = 0x00
        out[8 + lc] = 0x00
        return out
    }

    /** Encode a 1- or 2-byte ASN.1 tag. */
    fun encode_tag(tag: Long): ByteArray {
        if (tag and 0xFF00L == 0L) return byteArrayOf((tag and 0xFF).toByte())
        return byteArrayOf(((tag ushr 8) and 0xFF).toByte(), (tag and 0xFF).toByte())
    }

    /** Encode a BER length octet stream. */
    fun encode_length(len: Int): ByteArray = when {
        len < 0x80 -> byteArrayOf(len.toByte())
        len < 0x100 -> byteArrayOf(0x81.toByte(), len.toByte())
        len < 0x10000 -> byteArrayOf(
            0x82.toByte(),
            (len ushr 8 and 0xFF).toByte(),
            (len and 0xFF).toByte(),
        )
        else -> byteArrayOf(
            0x83.toByte(),
            (len ushr 16 and 0xFF).toByte(),
            (len ushr 8 and 0xFF).toByte(),
            (len and 0xFF).toByte(),
        )
    }

    /** Build a TLV (tag + length + value). */
    fun tlv(tag: Long, value: ByteArray = ByteArray(0)): ByteArray {
        val tag_b = encode_tag(tag)
        val len_b = encode_length(value.size)
        val out = ByteArray(tag_b.size + len_b.size + value.size)
        System.arraycopy(tag_b, 0, out, 0, tag_b.size)
        System.arraycopy(len_b, 0, out, tag_b.size, len_b.size)
        System.arraycopy(value, 0, out, tag_b.size + len_b.size, value.size)
        return out
    }

    /** Result of a response: the data body (BER-TLV-encoded) and SW1SW2. */
    data class Response(val data: ByteArray, val sw: Int) {
        // SGP.22 §5.7.1: a successful ES10 command is indicated by SW '90 00'
        // when no proactive command is pending, or by '91 XX' when one is
        // (e.g. a REFRESH queued by a preceding enable/disable). Both are
        // success and both carry a valid response body; only SW1='91' matters.
        val ok: Boolean get() = sw == 0x9000 || (sw ushr 8) == 0x91
        val sw_hex: String get() = "%04X".format(sw)
    }

    /** Split an APDU response into data + SW. */
    fun parse_response(apdu_response: ByteArray): Response {
        require(apdu_response.size >= 2) { "APDU response truncated" }
        val n = apdu_response.size
        val data = apdu_response.copyOfRange(0, n - 2)
        val sw = ((apdu_response[n - 2].toInt() and 0xFF) shl 8) or
            (apdu_response[n - 1].toInt() and 0xFF)
        return Response(data, sw)
    }
}

// Tiny BER-TLV walker used to pull individual fields out of ES10
// responses. Each call to next() advances over the next TLV at the
// current cursor depth; descend() opens up the value of a constructed
// TLV.

class BerTlvCursor(private val bytes: ByteArray, private val end: Int = bytes.size) {

    private var pos: Int = 0

    fun has_next(): Boolean = pos < end

    /** Returns (tag, value-bytes). Advances past the TLV. */
    fun next(): Pair<Long, ByteArray> {
        require(has_next()) { "BerTlvCursor exhausted" }
        var tag: Long = bytes[pos].toLong() and 0xFF
        pos++
        // Two-byte tag if low 5 bits are all 1 in the first byte.
        if (tag and 0x1FL == 0x1FL) {
            // Long-form tag: keep reading bytes while high bit set.
            var b: Long
            do {
                b = bytes[pos].toLong() and 0xFF
                tag = (tag shl 8) or b
                pos++
            } while (b and 0x80L != 0L)
        }
        // Length
        val first = bytes[pos].toInt() and 0xFF
        pos++
        val len: Int = when {
            first < 0x80 -> first
            else -> {
                val length_octets = first and 0x7F
                require(length_octets in 1..3) { "BER length octets out of range: $length_octets" }
                var value_length = 0
                repeat(length_octets) {
                    value_length = (value_length shl 8) or (bytes[pos].toInt() and 0xFF)
                    pos++
                }
                value_length
            }
        }
        require(pos + len <= end) { "TLV runs past container ($pos+$len > $end)" }
        val value = bytes.copyOfRange(pos, pos + len)
        pos += len
        return tag to value
    }

    /** Find the first TLV with the given tag; returns null if absent. */
    fun find(tag: Long): ByteArray? {
        while (has_next()) {
            val (t, v) = next()
            if (t == tag) return v
        }
        return null
    }
}
