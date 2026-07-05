package app.grapheneos.esim.rsp

import org.bouncycastle.asn1.ASN1Encoding
import org.bouncycastle.asn1.ASN1InputStream
import org.bouncycastle.asn1.ASN1Object
import org.bouncycastle.asn1.ASN1Primitive
import org.bouncycastle.asn1.ASN1Sequence
import org.bouncycastle.asn1.ASN1TaggedObject
import org.bouncycastle.asn1.BERTags
import org.bouncycastle.asn1.DEROctetString

// Minimal BER/DER helpers used by RspMessages. We deliberately do not
// pull in a generated SGP.22 schema — the LPA only needs to forward
// blobs to/from the eUICC and inspect a handful of fields. Treating
// each message as an `ASN1Sequence` of tagged children keeps the
// dependency surface small and the parsing reviewable.

object Asn1 {

    fun decode(bytes: ByteArray): ASN1Primitive =
        ASN1InputStream(bytes).use { it.readObject() }

    fun encode(obj: ASN1Object): ByteArray = obj.getEncoded(ASN1Encoding.DER)

    fun as_sequence(obj: ASN1Primitive): ASN1Sequence =
        obj as? ASN1Sequence ?: error("Expected SEQUENCE, got ${obj.javaClass.simpleName}")

    fun tag_number(obj: ASN1TaggedObject): Int = obj.tagNo

    fun octets(obj: ASN1Primitive): ByteArray = (obj as DEROctetString).octets

    // SGP.22 frequently uses [APPLICATION n] / [n] IMPLICIT tagging.
    // Resolve a tagged object's contained primitive without losing the
    // tag context.
    fun untag(obj: ASN1TaggedObject): ASN1Primitive =
        obj.baseObject.toASN1Primitive()

    const val TAG_APPLICATION = BERTags.APPLICATION
    const val TAG_CONTEXT = BERTags.CONTEXT_SPECIFIC
}
