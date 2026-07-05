package app.grapheneos.esim.rsp

import org.json.JSONObject

// SGP.22 §6.5.2 ES9+ functionExecutionStatus structure.
//
// Every ES9+ response carries:
//
//   header.functionExecutionStatus = {
//       status:          "Executed-Success" | "Failed" | "Expired",
//       statusCodeData:  {
//           subjectCode:        "8.<X>.<Y>",   -- what failed
//           reasonCode:         "<A>.<B>",     -- why
//           subjectIdentifier:  "<optional>",  -- iccid / matching-id
//           message:            "<optional>"
//       }
//   }
//
// We model this as EsNineStatus (raw fields) plus EsNineStatusCode
// (typed enum of well-known pairs). Anything that does not match a
// known pair becomes EsNineStatusCode.Unknown so we can still surface
// the raw codes to logs/UI without dropping information.

data class EsNineStatus(
    val status: String,
    val subject_code: String,
    val reason_code: String,
    val subject_identifier: String?,
    val message: String?,
) {
    val is_success: Boolean get() = status == STATUS_OK

    fun to_typed_code(): EsNineStatusCode = EsNineStatusCode.classify(subject_code, reason_code)

    companion object {
        const val STATUS_OK = "Executed-Success"
        const val STATUS_FAILED = "Failed"
        const val STATUS_EXPIRED = "Expired"

        fun parse(response: JSONObject): EsNineStatus? {
            val header = response.optJSONObject("header") ?: return null
            val status = header.optJSONObject("functionExecutionStatus") ?: return null
            val code = status.optString("status").takeIf { it.isNotEmpty() } ?: return null
            val data = status.optJSONObject("statusCodeData")
            return EsNineStatus(
                status = code,
                subject_code = data?.optString("subjectCode").orEmpty(),
                reason_code = data?.optString("reasonCode").orEmpty(),
                subject_identifier =
                    data?.optString("subjectIdentifier")?.takeIf { it.isNotEmpty() },
                message = data?.optString("message")?.takeIf { it.isNotEmpty() },
            )
        }
    }
}

// Well-known (subjectCode, reasonCode) pairs from SGP.22 v2.x §6.5.2 +
// the SGP.22 v3 amendments. The list below intentionally only covers
// the cases we react to differently — everything else falls through to
// Unknown and surfaces a generic error.

sealed class EsNineStatusCode {

    abstract val subject_code: String
    abstract val reason_code: String

    // ---- 8.1.x  Profile / matching-id problems ----
    data class InvalidMatchingId(
        override val subject_code: String,
        override val reason_code: String,
    ) : EsNineStatusCode()

    data class MatchingIdAlreadyAssigned(
        override val subject_code: String,
        override val reason_code: String,
    ) : EsNineStatusCode()

    // ---- 8.2.x  eUICC eligibility ----
    data class EuiccNotEligible(
        override val subject_code: String,
        override val reason_code: String,
    ) : EsNineStatusCode()

    // ---- 8.8.x  Download refused / profile policy ----
    data class DownloadRefused(
        override val subject_code: String,
        override val reason_code: String,
    ) : EsNineStatusCode()

    data class ProfilePolicyMismatch(
        override val subject_code: String,
        override val reason_code: String,
    ) : EsNineStatusCode()

    // ---- 8.9.x  Confirmation code ----
    data class ConfirmationCodeMissing(
        override val subject_code: String,
        override val reason_code: String,
    ) : EsNineStatusCode()

    data class ConfirmationCodeInvalid(
        override val subject_code: String,
        override val reason_code: String,
    ) : EsNineStatusCode()

    data class ConfirmationCodeRetriesExceeded(
        override val subject_code: String,
        override val reason_code: String,
    ) : EsNineStatusCode()

    // ---- 8.10.x  Authentication ----
    data class AuthenticationFailed(
        override val subject_code: String,
        override val reason_code: String,
    ) : EsNineStatusCode()

    // ---- 8.11.x  Server / transaction ----
    data class TransactionExpired(
        override val subject_code: String,
        override val reason_code: String,
    ) : EsNineStatusCode()

    data class SmdpUnavailable(
        override val subject_code: String,
        override val reason_code: String,
    ) : EsNineStatusCode()

    // ---- catch-all ----
    data class Unknown(
        override val subject_code: String,
        override val reason_code: String,
    ) : EsNineStatusCode()

    companion object {
        // SGP.22 §6.5.2.1 dotted codes are conventionally treated as
        // *prefix-matched* — the spec adds new reason codes within an
        // 8.x.y subject group over time, so matching on prefix avoids
        // having to chase every minor revision.
        fun classify(subject: String, reason: String): EsNineStatusCode = when {
            // SGP.22 v2.x folds confirmation-code errors into the
            // matching-id subject (8.2.7) with a per-failure reason
            // code. These reason-specific cases MUST come before the
            // generic 8.2.7 branch below.
            subject == "8.2.7" && reason.startsWith("6.") ->
                ConfirmationCodeMissing(subject, reason)
            subject == "8.2.7" && reason == "3.8" ->
                ConfirmationCodeInvalid(subject, reason)

            subject.startsWith("8.2.6") || subject.startsWith("8.2.5") ->
                InvalidMatchingId(subject, reason)
            subject.startsWith("8.2.7") ->
                MatchingIdAlreadyAssigned(subject, reason)
            subject.startsWith("8.2") ->
                EuiccNotEligible(subject, reason)

            subject.startsWith("8.8.5") ->
                ProfilePolicyMismatch(subject, reason)
            subject.startsWith("8.8") ->
                DownloadRefused(subject, reason)

            // SGP.22 v3 introduced a dedicated 8.9.x subject for
            // confirmation-code handling.
            subject.startsWith("8.9.5") ->
                ConfirmationCodeRetriesExceeded(subject, reason)
            subject.startsWith("8.9") ->
                ConfirmationCodeInvalid(subject, reason)

            subject.startsWith("8.10") ->
                AuthenticationFailed(subject, reason)

            subject.startsWith("8.11.5") ->
                TransactionExpired(subject, reason)
            subject.startsWith("8.11") ->
                SmdpUnavailable(subject, reason)

            else -> Unknown(subject, reason)
        }
    }
}
