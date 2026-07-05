package app.grapheneos.esim.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.grapheneos.esim.App
import app.grapheneos.esim.data.EuiccSlotEnumerator
import kotlinx.coroutines.flow.MutableStateFlow
import app.grapheneos.esim.ui.screens.AddProfileScreen
import app.grapheneos.esim.ui.screens.CarrierEntitlementScreen
import app.grapheneos.esim.ui.screens.DownloadScreen
import app.grapheneos.esim.ui.screens.ManualEntryScreen
import app.grapheneos.esim.ui.screens.ProfileDetailsScreen
import app.grapheneos.esim.ui.screens.ProfileListScreen
import app.grapheneos.esim.ui.screens.QrScanScreen
import app.grapheneos.esim.ui.screens.SlotPickerScreen
import app.grapheneos.esim.ui.screens.SmdsDiscoveryScreen
import app.grapheneos.esim.ui.theme.EsimTheme

// Hosts the user-facing navigation graph. Reached only via (there is no
// launcher icon — the app has no MAIN/LAUNCHER filter):
//   * MANAGE_EMBEDDED_SUBSCRIPTIONS — from the system eSIM Settings UI
//     (via the ManageActivity alias); opens at the profile list
//   * VIEW (LPA: deep link) — opens directly into the manual-entry
//     screen prefilled with the activation code

class MainActivity : ComponentActivity() {

    private val download_view_model: DownloadViewModel by viewModels()

    // Activation code handed back by the carrier-portal WebView (via an
    // LPA: redirect or the finishWithActivationCode bridge call). Collected
    // by the nav graph to route into the normal download flow.
    private val portal_activation_code = MutableStateFlow<String?>(null)

    // Launches the isolated carrier-portal WebView and surfaces its result.
    private val carrier_portal_launcher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        val code = data?.getStringExtra(CarrierPortalActivity.RESULT_ACTIVATION_CODE)
        if (result.resultCode == RESULT_OK && !code.isNullOrBlank()) {
            portal_activation_code.value = code
        }
        download_view_model.reset_entitlement()
    }

    override fun onCreate(saved_instance_state: Bundle?) {
        super.onCreate(saved_instance_state)
        enableEdgeToEdge()
        val app = application as App

        val deep_link_activation_code = extract_lpa_deep_link(intent)
        val start_destination = if (deep_link_activation_code != null) {
            Routes.manual_entry(prefill = deep_link_activation_code)
        } else {
            Routes.PROFILE_LIST
        }

        setContent {
            EsimTheme {
                val nav_controller = rememberNavController()

                // Drive the TS.43 carrier-entitlement outcome: open the
                // isolated portal WebView, or route a returned activation
                // code into the normal download flow.
                val entitlement by download_view_model.entitlement.collectAsState()
                LaunchedEffect(entitlement) {
                    when (val e = entitlement) {
                        is CarrierEntitlementUiState.OpenPortal -> {
                            carrier_portal_launcher.launch(
                                Intent(this@MainActivity, CarrierPortalActivity::class.java)
                                    .putExtra(CarrierPortalActivity.EXTRA_URL, e.url),
                            )
                        }
                        is CarrierEntitlementUiState.StartDownload -> {
                            download_view_model.reset_entitlement()
                            nav_controller.navigate(download_route(e.activation_code))
                        }
                        else -> Unit
                    }
                }

                // Activation code handed back by the carrier portal.
                val portal_code by portal_activation_code.collectAsState()
                LaunchedEffect(portal_code) {
                    portal_code?.let { code ->
                        portal_activation_code.value = null
                        nav_controller.navigate(download_route(code))
                    }
                }

                NavHost(
                    navController = nav_controller,
                    startDestination = start_destination,
                ) {
                    composable(Routes.PROFILE_LIST) {
                        ProfileListScreen(
                            repository = app.profile_repository,
                            on_add_profile = { nav_controller.navigate(Routes.ADD_PROFILE) },
                            on_select_profile = {
                                nav_controller.navigate(Routes.profile_details(it.iccid))
                            },
                        )
                    }
                    composable(Routes.ADD_PROFILE) {
                        AddProfileScreen(
                            on_back = { nav_controller.popBackStack() },
                            on_scan_qr = {
                                nav_controller.navigate(Routes.QR_SCAN)
                            },
                            on_manual_entry = {
                                nav_controller.navigate(Routes.manual_entry())
                            },
                            on_smds_lookup = {
                                nav_controller.navigate(Routes.SMDS_DISCOVERY)
                            },
                            on_carrier_setup = {
                                nav_controller.navigate(Routes.CARRIER_ENTITLEMENT)
                            },
                        )
                    }
                    composable(Routes.CARRIER_ENTITLEMENT) {
                        CarrierEntitlementScreen(
                            view_model = download_view_model,
                            on_back = {
                                download_view_model.reset_entitlement()
                                nav_controller.popBackStack()
                            },
                        )
                    }
                    composable(Routes.SMDS_DISCOVERY) {
                        SmdsDiscoveryScreen(
                            view_model = download_view_model,
                            on_back = {
                                download_view_model.reset_discovery()
                                nav_controller.popBackStack()
                            },
                            on_download = { profile ->
                                nav_controller.navigate(
                                    download_route(profile.to_activation_code()),
                                ) {
                                    popUpTo(Routes.SMDS_DISCOVERY) { inclusive = true }
                                }
                            },
                        )
                    }
                    composable(Routes.QR_SCAN) {
                        QrScanScreen(
                            on_back = { nav_controller.popBackStack() },
                            on_decoded = { code ->
                                // Replace the QR scan entry on the
                                // back stack with the next step so
                                // back-from-download lands on
                                // AddProfile, not the camera.
                                nav_controller.navigate(download_route(code)) {
                                    popUpTo(Routes.QR_SCAN) { inclusive = true }
                                }
                            },
                            on_manual_fallback = {
                                nav_controller.navigate(Routes.manual_entry()) {
                                    popUpTo(Routes.QR_SCAN) { inclusive = true }
                                }
                            },
                        )
                    }
                    composable(
                        route = Routes.MANUAL_ENTRY,
                        arguments = listOf(
                            navArgument("prefill") {
                                type = NavType.StringType
                                nullable = true
                                defaultValue = null
                            },
                        ),
                    ) { entry ->
                        val prefill = entry.arguments?.getString("prefill")
                        ManualEntryScreen(
                            initial_value = prefill,
                            on_back = { nav_controller.popBackStack() },
                            on_continue = { code ->
                                nav_controller.navigate(download_route(code))
                            },
                        )
                    }
                    composable(
                        route = Routes.SLOT_PICKER,
                        arguments = listOf(
                            navArgument("activation_code") { type = NavType.StringType },
                        ),
                    ) { entry ->
                        val activation_code =
                            entry.arguments?.getString("activation_code").orEmpty()
                        SlotPickerScreen(
                            slots = EuiccSlotEnumerator.list(applicationContext),
                            on_back = { nav_controller.popBackStack() },
                            on_slot_chosen = { slot ->
                                nav_controller.navigate(
                                    Routes.download(activation_code, slot_index = slot.slot_index),
                                ) {
                                    popUpTo(Routes.SLOT_PICKER) { inclusive = true }
                                }
                            },
                        )
                    }
                    composable(
                        route = Routes.DOWNLOAD,
                        arguments = listOf(
                            navArgument("activation_code") { type = NavType.StringType },
                            navArgument("switch") {
                                type = NavType.BoolType
                                defaultValue = true
                            },
                            navArgument("slot") {
                                type = NavType.IntType
                                defaultValue = -1
                            },
                        ),
                    ) { entry ->
                        val activation_code =
                            entry.arguments?.getString("activation_code").orEmpty()
                        val switch = entry.arguments?.getBoolean("switch") ?: true
                        val slot_index = entry.arguments?.getInt("slot")?.takeIf { it >= 0 }
                        DownloadScreen(
                            view_model = download_view_model,
                            activation_code_text = activation_code,
                            switch_after_download = switch,
                            slot_index = slot_index,
                            on_done = {
                                nav_controller.popBackStack(Routes.PROFILE_LIST, inclusive = false)
                            },
                            on_cancel = {
                                download_view_model.cancel()
                                nav_controller.popBackStack()
                            },
                        )
                    }
                    composable(
                        route = Routes.PROFILE_DETAILS,
                        arguments = listOf(navArgument("iccid") { type = NavType.StringType }),
                    ) { entry ->
                        val iccid = entry.arguments?.getString("iccid").orEmpty()
                        ProfileDetailsScreen(
                            iccid = iccid,
                            repository = app.profile_repository,
                            card_client = app.card_client,
                            on_back = { nav_controller.popBackStack() },
                        )
                    }
                }
            }
        }
    }

    // Decides whether to route a freshly-acquired activation code
    // through the slot picker or straight to the download screen.
    // Picker only fires when the device exposes more than one eUICC
    // (rare today; common on phones with both an internal eUICC and
    // a removable eUICC card).
    // Nav route for an activation code (slot picker on multi-eUICC, else
    // download). Thin wrapper over the shared helper with this context.
    private fun download_route(activation_code: String): String =
        route_after_activation_code(applicationContext, activation_code)

    private fun extract_lpa_deep_link(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_VIEW) return null
        val data = intent.data ?: return null
        if (!data.scheme.equals("lpa", ignoreCase = true)) return null
        // The full URI string is the activation code (LPA:1$smdp$matchingId).
        // Some QR encoders produce uppercase "LPA:" prefixes, others lowercase;
        // ActivationCode.parse handles both, but reconstruct from the URI so
        // we keep field separators intact.
        return data.toString()
    }
}
