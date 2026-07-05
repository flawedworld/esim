package app.grapheneos.esim.rsp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EsNineStatusTest {

    @Test fun parses_success_envelope() {
        val json = JSONObject(
            """
            {
              "header": {
                "functionExecutionStatus": {
                  "status": "Executed-Success"
                }
              }
            }
            """.trimIndent()
        )
        val parsed = EsNineStatus.parse(json)!!
        assertTrue(parsed.is_success)
    }

    @Test fun parses_full_failure_envelope() {
        val json = JSONObject(
            """
            {
              "header": {
                "functionExecutionStatus": {
                  "status": "Failed",
                  "statusCodeData": {
                    "subjectCode": "8.10.1",
                    "reasonCode": "3.9",
                    "subjectIdentifier": "89000000000000000",
                    "message": "auth no good"
                  }
                }
              }
            }
            """.trimIndent()
        )
        val parsed = EsNineStatus.parse(json)!!
        assertFalse(parsed.is_success)
        assertEquals("8.10.1", parsed.subject_code)
        assertEquals("3.9", parsed.reason_code)
        assertEquals("89000000000000000", parsed.subject_identifier)
        assertEquals("auth no good", parsed.message)
        assertTrue(parsed.to_typed_code() is EsNineStatusCode.AuthenticationFailed)
    }

    @Test fun returns_null_when_no_header() {
        assertNull(EsNineStatus.parse(JSONObject("{}")))
    }

    @Test fun classifies_confirmation_code_invalid_v2() {
        val typed = EsNineStatusCode.classify("8.2.7", "3.8")
        assertTrue(typed is EsNineStatusCode.ConfirmationCodeInvalid)
    }

    @Test fun classifies_confirmation_code_missing_v2() {
        val typed = EsNineStatusCode.classify("8.2.7", "6.1")
        assertTrue(typed is EsNineStatusCode.ConfirmationCodeMissing)
    }

    @Test fun classifies_confirmation_code_retries_exceeded() {
        val typed = EsNineStatusCode.classify("8.9.5", "1.0")
        assertTrue(typed is EsNineStatusCode.ConfirmationCodeRetriesExceeded)
    }

    @Test fun classifies_matching_id_already_assigned() {
        val typed = EsNineStatusCode.classify("8.2.7", "1.2")
        // 8.2.7 is the matching-id-already-assigned subject in v2.
        assertTrue(typed is EsNineStatusCode.MatchingIdAlreadyAssigned)
    }

    @Test fun classifies_download_refused() {
        val typed = EsNineStatusCode.classify("8.8.1", "3.9")
        assertTrue(typed is EsNineStatusCode.DownloadRefused)
    }

    @Test fun classifies_smdp_unavailable() {
        val typed = EsNineStatusCode.classify("8.11.1", "3.7")
        assertTrue(typed is EsNineStatusCode.SmdpUnavailable)
    }

    @Test fun unknown_codes_fall_through() {
        val typed = EsNineStatusCode.classify("9.99.99", "9.9")
        assertTrue(typed is EsNineStatusCode.Unknown)
        assertEquals("9.99.99", typed.subject_code)
    }

    @Test fun authenticate_failed_branch_takes_priority_over_unknown() {
        val typed = EsNineStatusCode.classify("8.10.5", "3.1")
        assertTrue(typed is EsNineStatusCode.AuthenticationFailed)
    }
}
