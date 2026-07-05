package app.grapheneos.esim.rsp

// FQDN comparison for the SGP.22 §3.1.2 mandatory check: the SM-DP+/SM-DS
// FQDN the LPA POSTed to must equal the FQDN inside the server-signed
// payload (ServerSigned1.serverAddress). Kept as a pure, dependency-free
// object so the security-critical equality is unit-testable in isolation.
object FqdnMatcher {

    /**
     * Normalise an FQDN for comparison: trim surrounding whitespace, drop
     * a single trailing root-label dot, and lowercase (DNS names are
     * case-insensitive). Does NOT do Unicode/punycode folding — RSP server
     * addresses are LDH ASCII per SGP.22.
     */
    fun normalize(fqdn: String): String = fqdn.trim().trimEnd('.').lowercase()

    /** True iff the two FQDNs are equal after [normalize]. */
    fun equal(a: String, b: String): Boolean = normalize(a) == normalize(b)
}
