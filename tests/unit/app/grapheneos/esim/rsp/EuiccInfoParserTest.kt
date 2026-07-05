package app.grapheneos.esim.rsp

import org.bouncycastle.asn1.ASN1EncodableVector
import org.bouncycastle.asn1.ASN1Encoding
import org.bouncycastle.asn1.DEROctetString
import org.bouncycastle.asn1.DERSequence
import org.bouncycastle.asn1.DERTaggedObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EuiccInfoParserTest {

    @Test fun extracts_svn_from_tagged_sequence() {
        val der = DERSequence(ASN1EncodableVector().apply {
            add(DERTaggedObject(false, 2, DEROctetString(byteArrayOf(0x02, 0x02, 0x00))))
        }).getEncoded(ASN1Encoding.DER)

        assertEquals("2.2.0", EuiccInfoParser.extract_svn(der))
    }

    @Test fun extracts_svn_from_application_tagged_outer() {
        val inner = DERSequence(ASN1EncodableVector().apply {
            add(DERTaggedObject(false, 2, DEROctetString(byteArrayOf(0x03, 0x00, 0x01))))
        })
        // SGP.22 wraps EuiccInfo1 in [APPLICATION 32] EXPLICIT — the outer
        // keeps the inner SEQUENCE's identifier intact. DERTaggedObject args
        // are (explicit, tagClass, tagNo, obj).
        val der = DERTaggedObject(
            true,
            org.bouncycastle.asn1.BERTags.APPLICATION,
            32,
            inner,
        ).getEncoded(ASN1Encoding.DER)

        assertEquals("3.0.1", EuiccInfoParser.extract_svn(der))
    }

    @Test fun returns_null_when_svn_missing() {
        val der = DERSequence(ASN1EncodableVector().apply {
            add(DERTaggedObject(false, 7, DEROctetString(byteArrayOf(0x00))))
        }).getEncoded(ASN1Encoding.DER)

        assertNull(EuiccInfoParser.extract_svn(der))
    }

    @Test fun returns_null_when_svn_wrong_length() {
        val der = DERSequence(ASN1EncodableVector().apply {
            add(DERTaggedObject(false, 2, DEROctetString(byteArrayOf(0x02, 0x02))))
        }).getEncoded(ASN1Encoding.DER)

        assertNull(EuiccInfoParser.extract_svn(der))
    }

    @Test fun handles_high_byte_unsigned() {
        val der = DERSequence(ASN1EncodableVector().apply {
            add(
                DERTaggedObject(
                    false, 2,
                    DEROctetString(byteArrayOf(0xFF.toByte(), 0x80.toByte(), 0x01)),
                ),
            )
        }).getEncoded(ASN1Encoding.DER)

        assertEquals("255.128.1", EuiccInfoParser.extract_svn(der))
    }
}
