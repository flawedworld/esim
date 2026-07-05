package app.grapheneos.esim

import android.app.Application
import app.grapheneos.esim.card.EuiccCardClient
import app.grapheneos.esim.data.ProfileRepository
import app.grapheneos.esim.data.Settings
import app.grapheneos.esim.rsp.EsNineClient

// Application-scoped singletons. We avoid a DI framework per the
// GrapheneOS guideline against "frameworks that exist solely to
// provide different paradigms"; lazy app fields are enough.

class App : Application() {

    val profile_repository: ProfileRepository by lazy { ProfileRepository(this) }
    val card_client: EuiccCardClient by lazy { EuiccCardClient.from(this) }
    val settings: Settings by lazy { Settings(this) }

    // Rebuildable rather than a plain lazy val: the ES9+ client captures an
    // SSLContext whose trust set depends on Settings.test_ca_enabled. When
    // the user toggles the test CA in advanced options we rebuild it so the
    // new trust set applies without needing a process restart.
    @Volatile
    private var _es9_client: EsNineClient? = null

    val es9_client: EsNineClient
        get() = _es9_client ?: synchronized(this) {
            _es9_client ?: EsNineClient.from(this).also { _es9_client = it }
        }

    /** Drop the cached ES9+ client so the next access rebuilds its trust set. */
    fun rebuild_es9_client() {
        synchronized(this) { _es9_client = null }
    }
}
