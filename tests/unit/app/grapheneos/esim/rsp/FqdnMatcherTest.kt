package app.grapheneos.esim.rsp

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// Tests the SGP.22 §3.1.2 FQDN-match equality. This guards a security
// check: if it wrongly returned true for a mismatch, a malicious/mis-
// configured SM-DP+ whose signed serverAddress differs from the address
// the LPA connected to would pass the app-layer check.
class FqdnMatcherTest {

    @Test fun identical_matches() {
        assertTrue(FqdnMatcher.equal("smdp.example.com", "smdp.example.com"))
    }

    @Test fun case_insensitive() {
        assertTrue(FqdnMatcher.equal("SMDP.Example.COM", "smdp.example.com"))
    }

    @Test fun trailing_root_dot_ignored() {
        assertTrue(FqdnMatcher.equal("smdp.example.com.", "smdp.example.com"))
    }

    @Test fun surrounding_whitespace_ignored() {
        assertTrue(FqdnMatcher.equal("  smdp.example.com \n", "smdp.example.com"))
    }

    @Test fun different_hosts_do_not_match() {
        assertFalse(FqdnMatcher.equal("smdp.example.com", "smdp.evil.com"))
    }

    @Test fun suffix_attack_does_not_match() {
        // Attacker registers a host that merely ends with the target.
        assertFalse(FqdnMatcher.equal("smdp.example.com", "smdp.example.com.evil.com"))
        assertFalse(FqdnMatcher.equal("smdp.example.com", "evilsmdp.example.com"))
    }

    @Test fun prefix_or_substring_does_not_match() {
        assertFalse(FqdnMatcher.equal("smdp.example.com", "smdp.example.co"))
        assertFalse(FqdnMatcher.equal("smdp.example.com", "example.com"))
    }

    @Test fun empty_only_matches_empty() {
        assertTrue(FqdnMatcher.equal("", ""))
        assertFalse(FqdnMatcher.equal("smdp.example.com", ""))
    }

    @Test fun normalize_is_idempotent() {
        val once = FqdnMatcher.normalize("SMDP.Example.COM.")
        assertTrue(once == FqdnMatcher.normalize(once))
    }
}
