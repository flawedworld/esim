package app.grapheneos.esim.ui

import android.app.Activity
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import app.grapheneos.esim.App
import app.grapheneos.esim.data.EuiccSlotEnumerator
import app.grapheneos.esim.ui.screens.DownloadScreen
import app.grapheneos.esim.ui.screens.ManualEntryScreen
import app.grapheneos.esim.ui.screens.QrScanScreen
import app.grapheneos.esim.ui.screens.SlotPickerScreen
import app.grapheneos.esim.ui.screens.SmdsDiscoveryScreen
import app.grapheneos.esim.ui.screens.TransferIntroScreen
import app.grapheneos.esim.ui.theme.EsimTheme

// Handles ACTION_TRANSFER_EMBEDDED_SUBSCRIPTIONS. There is no
// device-to-device transfer in the open AOSP EuiccService contract (and
// no onTransfer* service callback): a profile is bound to one eUICC and
// cannot be copied. A "transfer" is the carrier re-issuing the profile
// to this device, which the user then downloads. This activity therefore
// drops into a transfer-intro screen that routes into the existing
// download flow via SM-DS discovery or an activation code (QR / manual).

class TransferActivity : ComponentActivity() {

    private val download_view_model: DownloadViewModel by viewModels()

    override fun onCreate(saved_instance_state: Bundle?) {
        super.onCreate(saved_instance_state)
        enableEdgeToEdge()
        @Suppress("UNUSED_VARIABLE")
        val app = application as App

        setContent {
            EsimTheme {
                val nav_controller = rememberNavController()
                NavHost(
                    navController = nav_controller,
                    startDestination = Routes.TRANSFER_INTRO,
                ) {
                    composable(Routes.TRANSFER_INTRO) {
                        TransferIntroScreen(
                            on_back = { finish() },
                            on_smds_lookup = { nav_controller.navigate(Routes.SMDS_DISCOVERY) },
                            on_scan_qr = { nav_controller.navigate(Routes.QR_SCAN) },
                            on_manual_entry = { nav_controller.navigate(Routes.manual_entry()) },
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
                                ) { popUpTo(Routes.SMDS_DISCOVERY) { inclusive = true } }
                            },
                        )
                    }
                    composable(Routes.QR_SCAN) {
                        QrScanScreen(
                            on_back = { nav_controller.popBackStack() },
                            on_decoded = { code ->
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
                        ManualEntryScreen(
                            initial_value = entry.arguments?.getString("prefill"),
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
                                ) { popUpTo(Routes.SLOT_PICKER) { inclusive = true } }
                            },
                        )
                    }
                    composable(
                        route = Routes.DOWNLOAD,
                        arguments = listOf(
                            navArgument("activation_code") { type = NavType.StringType },
                            navArgument("switch") { type = NavType.BoolType; defaultValue = true },
                            navArgument("slot") { type = NavType.IntType; defaultValue = -1 },
                        ),
                    ) { entry ->
                        val slot_index = entry.arguments?.getInt("slot")?.takeIf { it >= 0 }
                        DownloadScreen(
                            view_model = download_view_model,
                            activation_code_text =
                                entry.arguments?.getString("activation_code").orEmpty(),
                            switch_after_download = entry.arguments?.getBoolean("switch") ?: true,
                            slot_index = slot_index,
                            on_done = {
                                setResult(Activity.RESULT_OK)
                                finish()
                            },
                            on_cancel = {
                                download_view_model.cancel()
                                setResult(Activity.RESULT_CANCELED)
                                finish()
                            },
                        )
                    }
                }
            }
        }
    }

    // Nav route for an activation code (slot picker on multi-eUICC, else
    // download). Thin wrapper over the shared helper with this context.
    private fun download_route(activation_code: String): String =
        route_after_activation_code(applicationContext, activation_code)
}
