package app.grapheneos.esim.rsp

import org.junit.Assert.assertEquals
import org.junit.Test
import java.security.MessageDigest

class ConfirmationCodeTest {

    @Test fun matches_double_hash_definition() {
        val cc = "MyCode42"
        val txn = byteArrayOf(0x01, 0x02, 0x03, 0x04)

        val expected = MessageDigest.getInstance("SHA-256").let { md ->
            val inner = md.digest(cc.toByteArray(Charsets.UTF_8))
            md.reset()
            md.update(inner)
            md.update(txn)
            md.digest()
        }

        val actual = ConfirmationCode.hash_cc(cc, txn)
        assertEquals(expected.toList(), actual.toList())
    }

    @Test fun different_transaction_ids_produce_different_hashes() {
        val a = ConfirmationCode.hash_cc("X", byteArrayOf(1))
        val b = ConfirmationCode.hash_cc("X", byteArrayOf(2))
        assert(!a.contentEquals(b))
    }
}
