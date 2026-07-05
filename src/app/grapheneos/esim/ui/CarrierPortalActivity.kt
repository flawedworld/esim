package app.grapheneos.esim.ui

import android.app.Activity
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import android.content.Intent
import android.util.Log
import app.grapheneos.esim.rsp.ActivationCode
import app.grapheneos.esim.rsp.CarrierPortalSecurity

// Carrier-portal WebView (GSMA TS.43 websheet).
//
// PRIVACY / ISOLATION — the whole point of this activity:
//   * A dedicated WebView data directory suffix keeps this WebView's
//     storage separate from the system browser / any other WebView.
//   * Ephemeral: cookies are not accepted, DOM storage / cache / form
//     data are off, and on both entry and exit we call
//     WebStorage.deleteAllData() + CookieManager.removeAllCookies(). No
//     portal state persists between sessions or mixes with the OS browser.
//   * No device data flows IN: the injected EuiccPortal JS bridge exposes
//     ONLY the six SGP.22/TS.43 return methods — the page can hand an
//     activation code back to the LPA but can never read the EID, IMEI,
//     profile list, or any identifier through the bridge.
//   * File and geolocation access are disabled; JavaScript is enabled
//     (portals require it).
//
// NAVIGATION — web navigation (http/https) is allowed freely, since real
// portals redirect through IdPs/CDNs/payment providers. The only thing we
// refuse is a non-web scheme (intent:, market:, tel:, custom deep links):
// those would hand off to an external app, taking the flow out of the
// isolated WebView and into the OS. Such navigations are dropped.
class CarrierPortalActivity : Activity() {

    private lateinit var web_view: WebView
    private var finished = false

    override fun onCreate(saved_instance_state: Bundle?) {
        super.onCreate(saved_instance_state)

        // The initial URL must be a web URL we can load in-page.
        val url = intent.getStringExtra(EXTRA_URL)
        if (url == null || !CarrierPortalSecurity.is_web_url(url)) {
            Log.w(TAG, "carrier portal opened with non-web URL; aborting")
            finish_cancelled()
            return
        }

        // Isolate this WebView's on-disk store from any other in the app.
        try {
            WebView.setDataDirectorySuffix(DATA_DIR_SUFFIX)
        } catch (e: Exception) {
            // Only throws if a WebView was already created in this process
            // with a different suffix; safe to proceed with the default.
            Log.w(TAG, "setDataDirectorySuffix failed (WebView already initialised)", e)
        }

        wipe_browsing_state()

        web_view = WebView(this).apply {
            with(settings) {
                javaScriptEnabled = true          // portals are JS-driven
                domStorageEnabled = false
                databaseEnabled = false
                cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
                setAllowFileAccess(false)
                setAllowFileAccessFromFileURLs(false)
                setAllowContentAccess(false)
                setGeolocationEnabled(false)
                @Suppress("DEPRECATION")
                setSaveFormData(false)
                mediaPlaybackRequiresUserGesture = true
                // No popups: window.open / target="_blank" would otherwise
                // create a second WebView we don't police. Keep everything
                // in the single, policed frame.
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
            }
            // Reject cookies for this WebView.
            CookieManager.getInstance().setAcceptCookie(false)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)

            webViewClient = PolicyWebViewClient()
            addJavascriptInterface(EuiccPortalBridge(), BRIDGE_NAME)
        }

        setContentView(web_view)
        web_view.loadUrl(url)
    }

    // Navigation policy:
    //   * http/https  → load in-page (allowed freely; real portals redirect
    //                   through IdP/CDN/payment domains).
    //   * LPA: URI     → a carrier-portal completion hand-off (the portal
    //                   redirects to the activation code instead of calling
    //                   the JS bridge). Treat exactly like
    //                   finishWithActivationCode: consume and return it.
    //   * any other scheme (intent:, market:, tel:, custom deep links) →
    //                   an external-app hand-off; drop it (never dispatch an
    //                   Intent) so the flow stays in the isolated WebView.
    private inner class PolicyWebViewClient : WebViewClient() {
        override fun shouldOverrideUrlLoading(
            view: WebView,
            request: WebResourceRequest,
        ): Boolean = handle_navigation(request.url?.toString())
    }

    // Returns true if the navigation was consumed (must not be loaded).
    private fun handle_navigation(target: String?): Boolean {
        if (ActivationCode.is_lpa_uri(target)) {
            Log.i(TAG, "portal handed back an LPA: activation code")
            finish_with_result(Intent().putExtra(RESULT_ACTIVATION_CODE, target))
            return true
        }
        if (CarrierPortalSecurity.is_external_app_launch(target)) {
            Log.w(TAG, "dropped non-web navigation (external-app scheme): $target")
            return true
        }
        return false // http/https: let the WebView load it in-page
    }

    // The JS bridge the portal calls back through. RETURN-VALUES ONLY —
    // no method exposes any device or eUICC information to the page.
    private inner class EuiccPortalBridge {
        @JavascriptInterface
        fun onPageLoaded() {
            Log.i(TAG, "portal reported ready")
        }

        @JavascriptInterface
        fun finishWithActivationCode(activationCode: String?) {
            finish_with_result(Intent().putExtra(RESULT_ACTIVATION_CODE, activationCode))
        }

        @JavascriptInterface
        fun finishWithDefaultSmdp(smdpFqdn: String?) {
            finish_with_result(Intent().putExtra(RESULT_DEFAULT_SMDP, smdpFqdn))
        }

        @JavascriptInterface
        fun finishWithRestoredIccid(iccid: String?) {
            finish_with_result(Intent().putExtra(RESULT_RESTORED_ICCID, iccid))
        }

        @JavascriptInterface
        fun finishWithError(errorCode: Int) {
            finish_with_result(Intent().putExtra(RESULT_PORTAL_ERROR, errorCode))
        }

        @JavascriptInterface
        fun userAbort() {
            finish_cancelled()
        }
    }

    private fun wipe_browsing_state() {
        try {
            WebStorage.getInstance().deleteAllData()
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
        } catch (e: Exception) {
            Log.w(TAG, "wipe_browsing_state failed", e)
        }
    }

    private fun finish_with_result(data: Intent) {
        if (finished) return
        finished = true
        setResult(Activity.RESULT_OK, data)
        finish()
    }

    private fun finish_cancelled() {
        if (finished) return
        finished = true
        setResult(Activity.RESULT_CANCELED)
        finish()
    }

    override fun onDestroy() {
        // Tear down the WebView and wipe every trace of the session.
        // Guard on isInitialized: onCreate may have bailed (bad initial
        // URL) before web_view was assigned.
        if (::web_view.isInitialized) {
            try {
                web_view.stopLoading()
                web_view.removeJavascriptInterface(BRIDGE_NAME)
                web_view.loadUrl("about:blank")
                web_view.clearHistory()
                web_view.clearCache(true)
                web_view.clearFormData()
                web_view.destroy()
            } catch (e: Exception) {
                Log.w(TAG, "WebView teardown failed", e)
            }
        }
        wipe_browsing_state()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "eSIM/CarrierPortal"
        private const val BRIDGE_NAME = "EuiccPortal"
        // Dedicated, app-private WebView store, isolated from any other.
        private const val DATA_DIR_SUFFIX = "esim-carrier-portal"

        const val EXTRA_URL = "url"

        const val RESULT_ACTIVATION_CODE = "activation_code"
        const val RESULT_DEFAULT_SMDP = "default_smdp"
        const val RESULT_RESTORED_ICCID = "restored_iccid"
        const val RESULT_PORTAL_ERROR = "portal_error"
    }
}
