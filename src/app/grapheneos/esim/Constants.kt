package app.grapheneos.esim

// SGP.22 mandates a User-Agent and X-Admin-Protocol header on every
// ES9+/ES11 HTTP request (SGP.22 §6.4 / this document §5.2, §5.3).

object Constants {

    // SGP.22 §6.4: the User-Agent SHALL be `<product>` where <product> is
    // exactly `gsma-rsp-lpad`; any extra info is optional (MAY, in an RFC
    // 7230 comment). We deliberately send ONLY the bare product token —
    // no app version, package name, or OS version — so the header does
    // not fingerprint the device / distinguish GrapheneOS users to every
    // SM-DP+ and SM-DS the LPA contacts. The spec's own example (§ example
    // messages) is likewise the bare `User-Agent: gsma-rsp-lpad`.
    const val USER_AGENT: String = "gsma-rsp-lpad"

    const val ADMIN_PROTOCOL_HEADER: String = "X-Admin-Protocol"
    const val ADMIN_PROTOCOL_VALUE: String = "gsma/rsp/v2.2.0"

    // GSMA root SM-DS.
    const val DEFAULT_SMDS_FQDN: String = "lpa.ds.gsma.com"

    // ES9+ endpoint shape.
    fun es9plus_url(smdp_fqdn: String, function_name: String): String =
        "https://$smdp_fqdn/gsma/rsp2/es9plus/$function_name"
}
