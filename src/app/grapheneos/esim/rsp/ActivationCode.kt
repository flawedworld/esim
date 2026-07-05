package app.grapheneos.esim.rsp

// GSMA universal activation-code parser (SGP.22 §4.1).
//
// Format:   LPA:1$<smdp-fqdn>$<matching-id>[$<oid>][$1]
//   field 1: format version, must be "1"
//   field 2: SM-DP+ FQDN
//   field 3: AC_Token (matching ID); MAY be empty in SM-DS root activation
//   field 4: optional SM-DP+ OID
//   field 5: optional confirmation-code-required flag ("1")

data class ActivationCode(
    val smdp_fqdn: String,
    val matching_id: String?,
    val smdp_oid: String?,
    val confirmation_code_required: Boolean,
) {
    companion object {

        private const val MAX_LENGTH = 254
        private val FQDN_REGEX = Regex(
            "^(?=.{1,253}$)([A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?\\.)+" +
                "[A-Za-z]{2,63}$"
        )

        // Shared bare-FQDN shape check (no scheme, no spaces). Reused for
        // validating a user-entered SM-DS/SM-DP+ address, and by parse().
        fun is_valid_fqdn(fqdn: String): Boolean =
            !fqdn.contains("://") && !fqdn.contains(' ') && FQDN_REGEX.matches(fqdn)

        fun parse(input: String): ActivationCode {
            // Strip the scheme prefix case-insensitively: the framework
            // lowercases a deep-link URI to "lpa:...", while a scanned QR
            // uses the canonical uppercase "LPA:". Length is checked on the
            // de-prefixed, trimmed payload (§4.1 bounds the code itself).
            val trimmed = input.trim()
            val stripped =
                if (trimmed.startsWith(SCHEME_PREFIX, ignoreCase = true)) {
                    trimmed.substring(SCHEME_PREFIX.length)
                } else {
                    trimmed
                }
            require(stripped.isNotEmpty()) { "Empty activation code" }
            require(stripped.length <= MAX_LENGTH) { "Activation code exceeds 254 characters" }

            val parts = stripped.split('$')
            require(parts.size in 3..5) {
                "Activation code must have 3-5 fields, got ${parts.size}"
            }

            val format_version = parts[0]
            require(format_version == "1") {
                "Unsupported activation-code format version: $format_version"
            }

            val fqdn = parts[1]
            require(fqdn.isNotEmpty()) { "SM-DP+ FQDN missing" }
            require(is_valid_fqdn(fqdn)) { "SM-DP+ FQDN failed shape check: $fqdn" }

            val matching_id = parts.getOrNull(2)?.takeIf { it.isNotEmpty() }
            val oid = parts.getOrNull(3)?.takeIf { it.isNotEmpty() }
            val cc_required = parts.getOrNull(4) == "1"

            return ActivationCode(fqdn, matching_id, oid, cc_required)
        }

        // The GSMA activation-code URI scheme prefix ("LPA:"). Public so
        // the carrier-portal WebView can recognise an LPA: hand-off.
        const val SCHEME_PREFIX = "LPA:"

        /** True if [url] is a GSMA LPA: activation-code URI. */
        fun is_lpa_uri(url: String?): Boolean =
            url != null && url.trim().startsWith(SCHEME_PREFIX, ignoreCase = true)
    }
}
