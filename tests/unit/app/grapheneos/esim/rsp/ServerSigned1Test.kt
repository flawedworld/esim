package app.grapheneos.esim.rsp

import org.bouncycastle.asn1.ASN1EncodableVector
import org.bouncycastle.asn1.ASN1Encoding
import org.bouncycastle.asn1.DEROctetString
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.DERTaggedObject
import org.bouncycastle.asn1.DERUTF8String
import org.junit.Assert.assertEquals
import org.junit.Test

class ServerSigned1Test {

    // Fail-closed: an untagged UTF8String is NOT accepted as serverAddress.
    // SGP.22 §5.7.13 tags serverAddress as [3]; only the tagged form counts,
    // so a payload that merely contains a bare UTF8String must be rejected
    // (we must not guess the address for the mandatory §3.1.2 FQDN check).
    @Test(expected = IllegalStateException::class)
    fun rejects_untagged_layout() {
        val der = DERSequence(ASN1EncodableVector().apply {
            add(DEROctetString(byteArrayOf(0x01, 0x02)))            // transactionId
            add(DEROctetString(byteArrayOf(0x03, 0x04)))            // euiccChallenge
            add(DERUTF8String("smdp.example.com"))                  // untagged — must NOT match
            add(DEROctetString(byteArrayOf(0x05, 0x06)))            // serverChallenge
        }).getEncoded(ASN1Encoding.DER)

        ServerSigned1(der).server_address
    }

    @Test fun parses_tagged_layout() {
        val der = DERSequence(ASN1EncodableVector().apply {
            add(DERTaggedObject(false, 0, DEROctetString(byteArrayOf(0x01))))
            add(DERTaggedObject(false, 1, DEROctetString(byteArrayOf(0x02))))
            add(DERTaggedObject(false, 3, DERUTF8String("rsp.gsma-test.com")))
            add(DERTaggedObject(false, 4, DEROctetString(byteArrayOf(0x03))))
        }).getEncoded(ASN1Encoding.DER)

        assertEquals("rsp.gsma-test.com", ServerSigned1(der).server_address)
    }

    @Test(expected = IllegalStateException::class)
    fun rejects_payload_without_utf8_string() {
        val der = DERSequence(ASN1EncodableVector().apply {
            add(DEROctetString(byteArrayOf(0x01)))
            add(DEROctetString(byteArrayOf(0x02)))
        }).getEncoded(ASN1Encoding.DER)

        ServerSigned1(der).server_address
    }
}
