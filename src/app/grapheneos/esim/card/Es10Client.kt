package app.grapheneos.esim.card

import android.content.Context
import android.service.euicc.EuiccProfileInfo
import android.util.Log
import app.grapheneos.esim.card.Es10Codec.InnerTag
import app.grapheneos.esim.card.Es10Codec.Tag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

// ES10 client that talks to the eUICC's ISD-R applet directly via OMAPI.
//
// Each operation:
//   1. Opens an ISD-R logical channel via OmapiSession.
//   2. Builds a STORE DATA APDU carrying the ES10 BER-TLV command.
//   3. Transmits the APDU and reads the response.
//   4. Parses the BER-TLV response body into something useful.
//   5. Closes the channel.
//
// We open and close per-operation rather than holding a long-lived
// channel because OMAPI sessions don't survive process suspension and
// other apps (carrier privileges) may need access between our ops.

class Es10Client(private val context: Context) {

    private val mutex = Mutex()

    /** ES10c.GetEID — returns the 16-byte EID as 32 hex chars. */
    suspend fun get_eid(): String? = mutex.withLock {
        run_es10 { channel ->
            val cmd = Es10Codec.tlv(Tag.GET_EID, Es10Codec.tlv(0x5C, byteArrayOf(0x5A.toByte())))
            val resp = exchange(channel, cmd) ?: return@run_es10 null
            // GetEidResponse ::= [62] SEQUENCE { eidValue [APPLICATION 26] OctetString }
            val outer = BerTlvCursor(resp).find(Tag.GET_EID)
                ?: return@run_es10 null
            val eid_bytes = BerTlvCursor(outer).find(0x5A)
                ?: return@run_es10 null
            eid_bytes.joinToString("") { "%02X".format(it) }
        }
    }

    /** ES10c.GetProfilesInfo — returns metadata for every installed profile. */
    suspend fun get_all_profiles(): List<ProfileSummary> = mutex.withLock {
        run_es10 { channel ->
            val cmd = Es10Codec.tlv(Tag.GET_PROFILES_INFO)
            val resp = exchange(channel, cmd) ?: return@run_es10 emptyList()
            // SGP.22 §5.7.5:
            //   ProfileInfoListResponse ::= [45] CHOICE {
            //       profileInfoListOk    [0] SEQUENCE OF ProfileInfo,  -- A0
            //       profileInfoListError [1] ProfileInfoListError }
            //   ProfileInfo ::= [PRIVATE 3] SEQUENCE { ICCID, ISD-P AID,
            //       profileState, profileNickname?, serviceProviderName?,
            //       profileName?, iconType?, icon?, profileClass? }
            // The success arm wraps the SEQUENCE OF ProfileInfo in a
            // context [0] constructed container (0xA0); the ProfileInfo
            // entries are its children, not direct children of BF2D. We
            // must descend into that wrapper first (matching EuiccPort).
            val outer = BerTlvCursor(resp).find(Tag.GET_PROFILES_INFO)
                ?: return@run_es10 emptyList()
            // profileInfoListError arm: no [0] wrapper, so no profiles.
            val list_ok = BerTlvCursor(outer).find(TAG_PROFILE_INFO_LIST_OK)
                ?: return@run_es10 emptyList()
            val cursor = BerTlvCursor(list_ok)
            val profiles = mutableListOf<ProfileSummary>()
            while (cursor.has_next()) {
                val (tag, value) = cursor.next()
                // Each ProfileInfo is tagged [PRIVATE 3] = 0xE3.
                if (tag != TAG_PROFILE_INFO) continue
                profiles += parse_profile_info(value)
            }
            profiles
        } ?: emptyList()
    }

    /** ES10b.GetEUICCChallenge — 16-byte challenge for SGP.22 mutual auth. */
    suspend fun get_euicc_challenge(): ByteArray? = mutex.withLock {
        run_es10 { channel ->
            val resp = exchange(channel, Es10Codec.tlv(Tag.GET_EUICC_CHALLENGE))
                ?: return@run_es10 null
            val outer = BerTlvCursor(resp).find(Tag.GET_EUICC_CHALLENGE)
                ?: return@run_es10 null
            BerTlvCursor(outer).find(0x80) ?: outer
        }
    }

    /** ES10b.GetEUICCInfo1 — minimal eUICC capability blob for ES9+ initiateAuthentication. */
    suspend fun get_euicc_info_1(): ByteArray? = mutex.withLock {
        run_es10 { channel ->
            exchange(channel, Es10Codec.tlv(Tag.GET_EUICC_INFO_1))
        }
    }

    // ---- internal -----------------------------------------------------

    private suspend fun <T> run_es10(body: (OmapiChannel) -> T): T? = withContext(Dispatchers.IO) {
        val session = try {
            // Bound the SEService connect: its callback may never fire if
            // the SE backend is wedged, which would otherwise hang the
            // caller forever. On timeout we fall through to null.
            withTimeout(OMAPI_CONNECT_TIMEOUT_MS) { OmapiSession.connect(context) }
        } catch (e: Exception) {
            Log.w(TAG, "OMAPI connect failed", e)
            return@withContext null
        }
        try {
            val channel = try {
                session.open_isdr_channel()
            } catch (e: Exception) {
                Log.w(TAG, "ISD-R channel open failed", e)
                return@withContext null
            }
            channel.use { body(it) }
        } finally {
            session.close()
        }
    }

    /**
     * Send a STORE DATA APDU over the OMAPI logical channel and return
     * the response BER-TLV body on SW=9000, or null on any other status
     * word. GET RESPONSE (SW=61 XX) chaining is handled inside OMAPI's
     * Channel.transmit(), so the response we receive here is already
     * complete; we do not chain at this layer.
     */
    private fun exchange(channel: OmapiChannel, command_tlv: ByteArray): ByteArray? {
        val request = Es10Codec.build_store_data(command_tlv)
        val response_apdu = try {
            channel.transmit(request)
        } catch (e: Exception) {
            Log.w(TAG, "transmit failed", e)
            return null
        }
        val parsed = Es10Codec.parse_response(response_apdu)
        if (!parsed.ok) {
            Log.w(TAG, "ES10 SW=${parsed.sw_hex}")
            return null
        }
        return parsed.data
    }

    private fun parse_profile_info(blob: ByteArray): ProfileSummary {
        var iccid: String? = null
        var nickname: String? = null
        var spn: String? = null
        var profile_name: String? = null
        var state = EuiccProfileInfo.PROFILE_STATE_UNSET
        var profile_class = EuiccProfileInfo.PROFILE_CLASS_UNSET
        val cursor = BerTlvCursor(blob)
        while (cursor.has_next()) {
            val (tag, value) = cursor.next()
            when (tag.toInt()) {
                InnerTag.ICCID -> iccid = decode_iccid(value)
                InnerTag.PROFILE_NICKNAME -> nickname = value.toString(Charsets.UTF_8)
                InnerTag.SERVICE_PROVIDER_NAME -> spn = value.toString(Charsets.UTF_8)
                InnerTag.PROFILE_NAME -> profile_name = value.toString(Charsets.UTF_8)
                InnerTag.PROFILE_STATE ->
                    if (value.isNotEmpty()) state = value[0].toInt()
                InnerTag.PROFILE_CLASS ->
                    if (value.isNotEmpty()) profile_class = value[0].toInt()
            }
        }
        return ProfileSummary(
            iccid = iccid.orEmpty(),
            nickname = nickname,
            service_provider_name = spn,
            profile_name = profile_name,
            state = state,
            profile_class = profile_class,
        )
    }

    /**
     * SGP.22 ICCID is encoded as packed BCD with the nibbles swapped
     * inside each byte (TLV E.118 convention). The eUICC also pads
     * with `0xF` when the ICCID is < 20 digits, which we strip.
     */
    private fun decode_iccid(value: ByteArray): String {
        val sb = StringBuilder(value.size * 2)
        for (b in value) {
            val byte = b.toInt() and 0xFF
            val low = byte and 0x0F
            val high = (byte ushr 4) and 0x0F
            // Swap nibbles per E.118.
            sb.append(low.toString(16))
            sb.append(high.toString(16))
        }
        return sb.toString().trimEnd('f', 'F').uppercase()
    }

    private companion object {
        const val TAG = "eSIM/Es10Client"
        // Bound the OMAPI SEService bind/connect handshake.
        const val OMAPI_CONNECT_TIMEOUT_MS = 15_000L

        // SGP.22 §5.7.5 ProfileInfoListResponse structure.
        // profileInfoListOk is context [0] constructed (0xA0); each
        // ProfileInfo is [PRIVATE 3] constructed (0xE3).
        const val TAG_PROFILE_INFO_LIST_OK = 0xA0L
        const val TAG_PROFILE_INFO = 0xE3L
    }
}

/**
 * Lightweight projection of an ES10 ProfileInfo, suitable for the
 * profile-list UI without exposing the @SystemApi EuiccProfileInfo
 * type directly.
 */
data class ProfileSummary(
    val iccid: String,
    val nickname: String?,
    val service_provider_name: String?,
    val profile_name: String?,
    val state: Int,
    val profile_class: Int,
) {
    val display_name: String
        get() = nickname?.takeIf { it.isNotBlank() }
            ?: service_provider_name?.takeIf { it.isNotBlank() }
            ?: profile_name?.takeIf { it.isNotBlank() }
            ?: iccid

    val is_enabled: Boolean
        get() = state == EuiccProfileInfo.PROFILE_STATE_ENABLED
}
