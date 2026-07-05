package app.grapheneos.esim.data

import android.content.Context
import app.grapheneos.esim.Constants
import app.grapheneos.esim.rsp.ActivationCode

// User-tunable LPA settings, backed by SharedPreferences.
//
// Currently just the SM-DS (discovery server) address. SM-DS discovery
// sends the eUICC's EID to this server, so the address is user-visible
// and user-overridable: it defaults to the GSMA root SM-DS. Discovery is
// never performed automatically as a side effect of reading this value;
// it only happens when the user triggers a lookup (or a privileged
// caller invokes getDefaultDownloadableSubscriptionList).
class Settings(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /**
     * The configured SM-DS FQDN, or [Constants.DEFAULT_SMDS_FQDN] if the
     * user has not overridden it. Never null/blank. Setting a blank value
     * restores the default; a non-blank value must be a bare FQDN.
     */
    var smds_address: String
        get() = prefs.getString(KEY_SMDS_ADDRESS, null)
            ?.takeIf { it.isNotBlank() }
            ?: Constants.DEFAULT_SMDS_FQDN
        set(value) {
            val trimmed = value.trim()
            // Validate as a bare FQDN before persisting so a bad value can
            // never be POSTed to. Blank resets to the default.
            require(trimmed.isEmpty() || ActivationCode.is_valid_fqdn(trimmed)) {
                "SM-DS address must be a bare FQDN"
            }
            prefs.edit().apply {
                if (trimmed.isEmpty()) remove(KEY_SMDS_ADDRESS)
                else putString(KEY_SMDS_ADDRESS, trimmed)
            }.apply()
        }

    /** True if this override is set (custom, not the GSMA default). */
    val smds_address_is_custom: Boolean
        get() = prefs.getString(KEY_SMDS_ADDRESS, null)?.isNotBlank() == true

    /**
     * Whether the GSMA test CI root is trusted for SM-DP+/SM-DS TLS, IN
     * ADDITION to the production CI (which is always trusted). Defaults to
     * false. Intended only for testing against test RSP servers: enabling
     * it lets a server whose chain roots at the GSMA *test* CI validate,
     * which a production server's chain never needs. The production CI is
     * never removed, so real activations keep working either way.
     *
     * SECURITY: trusting the test CI weakens the pinning guarantee — a test
     * SM-DP+ could then present a valid-looking chain. The UI gates enabling
     * this behind an explicit confirmation warning. Off by default.
     */
    var test_ca_enabled: Boolean
        get() = prefs.getBoolean(KEY_TEST_CA_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_TEST_CA_ENABLED, value).apply()
        }

    private companion object {
        const val PREFS_NAME = "esim_settings"
        const val KEY_SMDS_ADDRESS = "smds_address"
        const val KEY_TEST_CA_ENABLED = "test_ca_enabled"
    }
}
