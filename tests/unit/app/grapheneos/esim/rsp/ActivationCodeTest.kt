package app.grapheneos.esim.rsp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActivationCodeTest {

    @Test fun parses_full_form() {
        val ac = ActivationCode.parse(
            "LPA:1\$smdp.example.com\$04386-AGYFT-A74Y8-3F815\$1.3.6.1.4.1.31746\$1"
        )
        assertEquals("smdp.example.com", ac.smdp_fqdn)
        assertEquals("04386-AGYFT-A74Y8-3F815", ac.matching_id)
        assertEquals("1.3.6.1.4.1.31746", ac.smdp_oid)
        assertTrue(ac.confirmation_code_required)
    }

    @Test fun parses_without_lpa_prefix() {
        val ac = ActivationCode.parse("1\$rsp.truphone.com\$QR1234567890")
        assertEquals("rsp.truphone.com", ac.smdp_fqdn)
        assertEquals("QR1234567890", ac.matching_id)
        assertNull(ac.smdp_oid)
        assertFalse(ac.confirmation_code_required)
    }

    @Test fun parses_smds_root_form_with_empty_matching_id() {
        val ac = ActivationCode.parse("1\$lpa.ds.gsma.com\$")
        assertEquals("lpa.ds.gsma.com", ac.smdp_fqdn)
        assertNull(ac.matching_id)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejects_wrong_format_version() {
        ActivationCode.parse("LPA:2\$smdp.example.com\$X")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejects_scheme_in_fqdn() {
        ActivationCode.parse("LPA:1\$https://smdp.example.com\$X")
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejects_overlong_input() {
        val long_fqdn = "a".repeat(260)
        ActivationCode.parse("LPA:1\$$long_fqdn\$X")
    }
}
