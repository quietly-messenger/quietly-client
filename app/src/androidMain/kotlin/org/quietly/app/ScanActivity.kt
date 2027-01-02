package org.quietly.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.ui.viewinterop.AndroidView
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import org.quietly.app.ui.ScanFrame
import java.util.concurrent.Executors

/** Looks for one QR code and gives its text back. Nothing is stored. */
class ScanActivity : ComponentActivity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val reader = QRCodeReader()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val black = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(black, black)
        val view = PreviewView(this)
        val core = quietly.core
        setContent {
            ScanFrame(core.look(), intent.getStringExtra(TITLE).orEmpty(), onClose = ::finish) { modifier -> AndroidView({ view }, modifier) }
        }
        val ready = ProcessCameraProvider.getInstance(this)
        ready.addListener({
            val cameras = ready.get()
            val preview = Preview.Builder().build().apply { surfaceProvider = view.surfaceProvider }
            val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                .apply { setAnalyzer(worker, ::look) }
            val selector = if (cameras.hasCamera(CameraSelector.DEFAULT_BACK_CAMERA)) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
            try {
                cameras.bindToLifecycle(this, selector, preview, analysis)
            } catch (e: IllegalArgumentException) {
                finish() // the camera does not work
            } catch (e: IllegalStateException) {
                finish()
            }
        }, mainExecutor)
    }

    private fun look(image: ImageProxy) = image.use {
        val plane = it.planes[0]
        val light = ByteArray(plane.buffer.remaining()).also(plane.buffer::get)
        val text = read(light, plane.rowStride, it.width, it.height) ?: return@use
        runOnUiThread {
            if (isFinishing) return@runOnUiThread
            setResult(RESULT_OK, Intent().putExtra(TEXT, text))
            finish()
        }
    }

    private fun read(light: ByteArray, stride: Int, width: Int, height: Int): String? = try {
        if (light.size < stride * (height - 1) + width) null
        else {
            // The last row may be shorter than the others.
            val rows = if (light.size < stride * height) light.copyOf(stride * height) else light
            reader.decode(BinaryBitmap(HybridBinarizer(PlanarYUVLuminanceSource(rows, stride, height, 0, 0, width, height, false))), HINTS).text
        }
    } catch (e: ReaderException) {
        null // no code in this picture
    } finally {
        reader.reset()
    }

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    companion object {
        const val TITLE = "title"
        const val TEXT = "text"

        /** Safety codes are bytes, and every byte has to come back as it was. */
        private val HINTS = mapOf(DecodeHintType.CHARACTER_SET to "ISO-8859-1", DecodeHintType.TRY_HARDER to true)
    }
}
