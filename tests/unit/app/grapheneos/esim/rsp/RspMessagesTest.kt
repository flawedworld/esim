package app.grapheneos.esim.rsp

import org.bouncycastle.asn1.ASN1EncodableVector
import org.bouncycastle.asn1.ASN1Encoding
import org.bouncycastle.asn1.DEROctetString
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.DERTaggedObject
import org.junit.Assert.assertArrayEquals
import org.junit.Test

class RspMessagesTest {

    // SGP.22: transactionId is the [0]-tagged OCTET STRING. Fixtures use
    // the tagged form to match what a real eUICC actually returns (the
    // parser matches tag [0] specifically, not "first OCTET STRING").

    @Test fun extracts_tagged_transaction_id() {
        val txn = byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte())
        val outer = DERSequence(
            ASN1EncodableVector().apply {
                add(DERTaggedObject(false, 0, DEROctetString(txn)))     // transactionId [0]
                add(DEROctetString(byteArrayOf(0x11, 0x22)))            // e.g. a challenge
            }
        ).getEncoded(ASN1Encoding.DER)

        assertArrayEquals(txn, AuthenticateServerResponse(outer).transaction_id)
    }

    @Test fun ignores_other_octet_strings_and_finds_tag_0() {
        // A non-[0] OCTET STRING appears BEFORE the tagged transactionId;
        // the parser must skip it and return the [0]-tagged value.
        val txn = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08)
        val outer = DERSequence(
            ASN1EncodableVector().apply {
                add(DEROctetString(byteArrayOf(0xAA.toByte(), 0xBB.toByte())))  // decoy
                add(DERTaggedObject(false, 0, DEROctetString(txn)))             // transactionId [0]
            }
        ).getEncoded(ASN1Encoding.DER)

        assertArrayEquals(txn, AuthenticateServerResponse(outer).transaction_id)
    }

    @Test fun extracts_transaction_id_from_nested_sequence() {
        val txn = byteArrayOf(0x09, 0x0A, 0x0B, 0x0C)
        val inner = DERSequence(
            ASN1EncodableVector().apply {
                add(DERTaggedObject(false, 0, DEROctetString(txn)))
            }
        )
        val outer = DERSequence(
            ASN1EncodableVector().apply { add(DERTaggedObject(true, 1, inner)) }
        ).getEncoded(ASN1Encoding.DER)

        assertArrayEquals(txn, AuthenticateServerResponse(outer).transaction_id)
    }

    @Test(expected = IllegalStateException::class)
    fun rejects_response_without_tagged_transaction_id() {
        val outer = DERSequence(
            ASN1EncodableVector().apply {
                add(DEROctetString(byteArrayOf(0x01, 0x02)))   // untagged only — no [0]
            }
        ).getEncoded(ASN1Encoding.DER)

        AuthenticateServerResponse(outer).transaction_id
    }
}
