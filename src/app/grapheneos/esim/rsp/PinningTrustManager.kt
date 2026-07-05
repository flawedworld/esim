package app.grapheneos.esim.rsp

import android.content.Context
import android.util.Log
import app.grapheneos.esim.data.Settings
import java.io.InputStream
import java.security.KeyStore
import java.security.cert.Certificate
import java.security.cert.CertificateFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

// Builds an SSLContext whose trust manager only honours certificates
// chaining to the GSMA Certificate Issuer root bundled at
// res/raw/gsma_ci_roots.pem (SGP.22 §4.5.2). That bundle contains exactly
// one root: GSM Association - RSP2 Root CI1, the production GSMA CI, and
// it is ALWAYS trusted.
//
// The GSMA *test* CI roots (res/raw/gsma_test_ci_roots.pem) are trusted
// ONLY when the user has explicitly enabled the test-CA toggle in the
// app's advanced options (Settings.test_ca_enabled), and even then they
// are ADDED to — never substituted for — the production root. This lets a
// tester validate against test RSP servers without ever removing the
// production pinning that real activations depend on. Enabling it is
// gated behind a confirmation warning in the UI because trusting a test
// CI lets a test SM-DP+ present a valid-looking chain.

object PinningTrustManager {

    private const val TAG = "eSIM/PinningTrustManager"
    private const val PROD_RESOURCE = "gsma_ci_roots"
    private const val TEST_RESOURCE = "gsma_test_ci_roots"
    private const val KEYSTORE_TYPE = "PKCS12"

    fun create_ssl_context(context: Context): SSLContext {
        val keystore = build_keystore(context)
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        tmf.init(keystore)
        // "TLS" negotiates the best mutually-supported version. SGP.22
        // §2.6.6 mandates TLS 1.2 as the MINIMUM; many production SM-DP+
        // servers still negotiate 1.2, so we must NOT pin to 1.3-only
        // (SSLContext.getInstance("TLSv1.3") would refuse a 1.2 server and
        // break real activations). Conscrypt enables 1.2+1.3 by default.
        return SSLContext.getInstance("TLS").apply {
            init(null, tmf.trustManagers, null)
        }
    }

    private fun build_keystore(context: Context): KeyStore {
        val keystore = KeyStore.getInstance(KEYSTORE_TYPE).apply { load(null, null) }

        val prod_certs = read_resource(context, PROD_RESOURCE)
        check(prod_certs.isNotEmpty()) {
            "GSMA CI production bundle is empty — this build cannot pin SM-DP+/SM-DS"
        }
        prod_certs.forEachIndexed { idx, cert ->
            keystore.setCertificateEntry("gsma-ci-prod-$idx", cert)
        }
        Log.i(TAG, "Loaded ${prod_certs.size} prod CI roots")

        // Additive test-CI trust, only when the user has explicitly opted
        // in. The production roots above are always present regardless.
        if (Settings(context).test_ca_enabled) {
            val test_certs = read_resource(context, TEST_RESOURCE)
            test_certs.forEachIndexed { idx, cert ->
                keystore.setCertificateEntry("gsma-ci-test-$idx", cert)
            }
            Log.w(TAG, "TEST CA TRUST ENABLED: added ${test_certs.size} test CI roots " +
                "in addition to production — test SM-DP+/SM-DS servers will validate")
        }

        return keystore
    }

    private fun read_resource(context: Context, name: String): List<Certificate> {
        val id = context.resources.getIdentifier(name, "raw", context.packageName)
        if (id == 0) return emptyList()
        return try {
            context.resources.openRawResource(id).use(::parse_certificates)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read R.raw.$name", e)
            emptyList()
        }
    }

    private fun parse_certificates(stream: InputStream): List<Certificate> {
        val factory = CertificateFactory.getInstance("X.509")
        return factory.generateCertificates(stream).toList()
    }
}
