package app.grapheneos.esim.rsp

import android.net.Uri

// Navigation policy for the carrier-portal WebView (GSMA TS.43 websheet).
//
// Deliberately permissive about *web* navigation: real carrier portals
// redirect through identity providers, CDNs, and payment processors, so a
// per-domain allowlist would break them. We allow all http(s) navigation
// and rely on the WebView's own state isolation (dedicated data dir,
// cookies off, wiped every session — see CarrierPortalActivity) to keep
// the portal from mixing state with the system browser.
//
// What we DO block: non-web URL schemes. Those (intent:, market:, tel:,
// mailto:, custom app deep-links, etc.) are how a page hands off to an
// external app — which would take the flow out of our isolated WebView
// and into the OS. Anything that is not http/https is refused; the page
// stays in the WebView or the navigation is simply dropped.
//
// Pure and dependency-light (only android.net.Uri) so it stays testable.
object CarrierPortalSecurity {

    /** True if the WebView may load [url] itself (an http/https page). */
    fun is_web_url(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val scheme = try {
            Uri.parse(url).scheme?.lowercase()
        } catch (e: Exception) {
            return false
        }
        return scheme == "https" || scheme == "http"
    }

    /**
     * True if a navigation to [url] would leave the WebView for an
     * external app (i.e. it is not a web URL we handle in-page). The
     * caller should consume — and not dispatch — such navigations.
     */
    fun is_external_app_launch(url: String?): Boolean = !is_web_url(url)
}
