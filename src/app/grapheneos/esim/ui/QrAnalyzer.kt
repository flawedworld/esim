package app.grapheneos.esim.ui

import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import java.util.EnumMap
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

// ImageAnalysis.Analyzer that decodes QR codes from CameraX YUV frames
// using ZXing. Modelled on GrapheneOS/Camera's QRAnalyzer (MIT) — we
// keep its byte-buffer reuse and decode/invert fallback, drop the
// activity coupling, and stop dispatching after the first successful
// scan so the caller can navigate away without race conditions.

class QrAnalyzer(
    private val on_decoded: (String) -> Unit,
) : ImageAnalysis.Analyzer {

    private val reader = MultiFormatReader().apply {
        val hints = EnumMap<DecodeHintType, Any>(DecodeHintType::class.java)
        hints[DecodeHintType.POSSIBLE_FORMATS] = listOf(BarcodeFormat.QR_CODE)
        hints[DecodeHintType.TRY_HARDER] = true
        setHints(hints)
    }

    private var image_data: ByteArray = ByteArray(0)
    private val finished = AtomicBoolean(false)

    override fun analyze(image: ImageProxy) {
        if (finished.get()) {
            image.close()
            return
        }
        try {
            decode_or_close(image)?.let { text ->
                if (finished.compareAndSet(false, true)) {
                    on_decoded(text)
                }
            }
        } finally {
            image.close()
        }
    }

    private fun decode_or_close(image: ImageProxy): String? {
        val plane = image.planes[0]
        val buffer = plane.buffer
        if (image_data.size != buffer.capacity()) {
            image_data = ByteArray(buffer.capacity())
        }
        buffer.get(image_data)

        // Centred square crop sized to the smaller dimension. The
        // viewfinder overlay in QrScanScreen draws a similarly-sized
        // square so the scanning area visually matches the decoded
        // region.
        val side = min(image.width, image.height)
        val left = (image.width - side) / 2
        val top = (image.height - side) / 2

        // PlanarYUVLuminanceSource is a Java (zxing) constructor whose
        // parameters can't be named from Kotlin. Positional args, in order:
        // yuvData, dataWidth, dataHeight, left, top, width, height,
        // reverseHorizontal.
        val source = PlanarYUVLuminanceSource(
            image_data,
            plane.rowStride,
            image.height,
            left,
            top,
            side,
            side,
            false,
        )

        val bitmap = BinaryBitmap(HybridBinarizer(source))
        reader.reset()
        return try {
            reader.decodeWithState(bitmap).text
        } catch (_: ReaderException) {
            // QR codes printed dark-on-light vs light-on-dark: try the
            // inverted source before giving up on this frame.
            val inverted = BinaryBitmap(HybridBinarizer(source.invert()))
            reader.reset()
            try {
                reader.decodeWithState(inverted).text
            } catch (_: ReaderException) {
                null
            }
        }
    }
}
