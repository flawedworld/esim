package app.grapheneos.esim.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.viewfinder.core.ImplementationMode
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import app.grapheneos.esim.R
import app.grapheneos.esim.ui.QrAnalyzer
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.min

// Live QR-code scanner. CameraX-driven preview with a centred
// viewfinder overlay; on a successful decode we close the camera and
// hand the raw decoded text up to the caller.
//
// Permission contract: the screen is the runtime owner of the CAMERA
// permission grant. If the permission is not yet held we show a
// rationale + grant button; if it is denied permanently we offer the
// "type code instead" fallback.

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QrScanScreen(
    on_back: () -> Unit,
    on_decoded: (String) -> Unit,
    on_manual_fallback: () -> Unit,
) {
    val context = LocalContext.current
    var permission_granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED
        )
    }
    val permission_denied_once = remember { mutableStateOf(false) }

    val request_permission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permission_granted = granted
        if (!granted) permission_denied_once.value = true
    }

    LaunchedEffect(Unit) {
        if (!permission_granted) {
            request_permission.launch(Manifest.permission.CAMERA)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.qr_scan_title)) },
                navigationIcon = {
                    IconButton(onClick = on_back) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.content_desc_back),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
        ) {
            when {
                permission_granted -> CameraPreview(on_decoded = on_decoded)
                permission_denied_once.value -> PermissionDeniedBlock(
                    on_retry = { request_permission.launch(Manifest.permission.CAMERA) },
                    on_manual_fallback = on_manual_fallback,
                )
                else -> RequestingPermissionBlock()
            }
        }
    }
}

@Composable
private fun CameraPreview(on_decoded: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycle_owner = LocalLifecycleOwner.current
    val analyzer_executor = remember { Executors.newSingleThreadExecutor() }
    // QrAnalyzer runs on analyzer_executor (a background thread), but
    // on_decoded navigates the Compose NavController, which must be touched
    // only on the main thread. Marshal the decoded result back to the main
    // thread before invoking the caller's navigation.
    val main_executor = remember { ContextCompat.getMainExecutor(context) }
    val on_decoded_main: (String) -> Unit = { code ->
        main_executor.execute { on_decoded(code) }
    }

    // CameraX hands us a SurfaceRequest each time the Preview use case needs
    // a surface; CameraXViewfinder consumes the latest one. This is the
    // modern Compose-native replacement for camera-view's PreviewView.
    val surface_request = remember { mutableStateOf<SurfaceRequest?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            analyzer_executor.shutdown()
            ProcessCameraProvider.getInstance(context).get().unbindAll()
        }
    }

    LaunchedEffect(Unit) {
        val camera_provider = ProcessCameraProvider.awaitInstance(context)
        val preview = Preview.Builder().build().apply {
            setSurfaceProvider { request -> surface_request.value = request }
        }
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
            .apply {
                setAnalyzer(analyzer_executor, QrAnalyzer(on_decoded_main))
            }
        val selector = CameraSelector.DEFAULT_BACK_CAMERA
        camera_provider.unbindAll()
        camera_provider.bindToLifecycle(lifecycle_owner, selector, preview, analysis)
    }

    Box(Modifier.fillMaxSize()) {
        surface_request.value?.let { request ->
            CameraXViewfinder(
                surfaceRequest = request,
                implementationMode = ImplementationMode.EXTERNAL,
                modifier = Modifier.fillMaxSize(),
            )
        }
        ViewfinderOverlay(Modifier.fillMaxSize())
    }
}

// Awaits ProcessCameraProvider.getInstance(...).get() without blocking.
// Listenable futures from the camera-core artifact are simple enough
// that we do not need androidx.concurrent.futures-ktx just for this.
private suspend fun ProcessCameraProvider.Companion.awaitInstance(
    context: android.content.Context,
): ProcessCameraProvider {
    val future = getInstance(context)
    return kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        future.addListener(
            { runCatching { future.get() }.fold(cont::resume, cont::resumeWithException) },
            ContextCompat.getMainExecutor(context),
        )
    }
}

@Composable
private fun ViewfinderOverlay(modifier: Modifier) {
    Canvas(modifier) {
        val side = min(size.width, size.height) * 0.7f
        val top_left = Offset(
            x = (size.width - side) / 2,
            y = (size.height - side) / 2,
        )
        drawRect(
            color = Color.White.copy(alpha = 0.85f),
            topLeft = top_left,
            size = Size(side, side),
            style = Stroke(
                width = 4f,
                pathEffect = PathEffect.cornerPathEffect(24f),
            ),
        )
    }
}

@Composable
private fun RequestingPermissionBlock() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(stringResource(R.string.qr_scan_requesting_permission))
    }
}

@Composable
private fun PermissionDeniedBlock(
    on_retry: () -> Unit,
    on_manual_fallback: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.qr_scan_no_permission_body),
            style = androidx.compose.material3.MaterialTheme.typography.bodyLarge,
        )
        Button(
            onClick = on_retry,
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        ) { Text(stringResource(R.string.qr_scan_grant_permission)) }
        OutlinedButton(
            onClick = on_manual_fallback,
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        ) { Text(stringResource(R.string.qr_scan_type_instead)) }
    }
}
