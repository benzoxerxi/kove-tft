package com.benzos.kovetft

import com.benzos.kovetft.core.*

import android.os.Handler
import android.os.Looper
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors


private class QrAnalyzer(private val onFound: (String) -> Unit) : ImageAnalysis.Analyzer {
    private val reader = MultiFormatReader().apply {
        setHints(
            mapOf(
                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                DecodeHintType.TRY_HARDER to true,
            )
        )
    }
    @Volatile private var done = false
    private val main = Handler(Looper.getMainLooper())

    override fun analyze(image: ImageProxy) {
        try {
            if (done) return
            val plane = image.planes[0]
            val w = image.width
            val h = image.height
            val rowStride = plane.rowStride
            val buffer = plane.buffer
            val raw = ByteArray(rowStride * h)
            buffer.rewind()
            buffer.get(raw)
            val y = ByteArray(w * h)
            for (r in 0 until h) {
                System.arraycopy(raw, r * rowStride, y, r * w, w)
            }
            val source = PlanarYUVLuminanceSource(y, w, h, 0, 0, w, h, false)
            val bitmap = BinaryBitmap(HybridBinarizer(source))
            try {
                val result = reader.decodeWithState(bitmap)
                if (result.text.isNotBlank()) {
                    done = true
                    main.post { onFound(result.text) }
                }
            } catch (_: Exception) {
                // not a QR in this frame
            } finally {
                reader.reset()
            }
        } catch (_: Exception) {
        } finally {
            image.close()
        }
    }
}

@Composable
fun QrScannerDialog(onResult: (String) -> Unit, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val main = remember { Handler(Looper.getMainLooper()) }
    val executor = remember { Executors.newSingleThreadExecutor() }
    val previewView = remember {
        PreviewView(ctx).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    var status by remember { mutableStateOf(Lang.t("QR კოდი დაშბორდზე — დაამიზნე", "Point at the QR code on the dashboard")) }
    var found by remember { mutableStateOf(false) }

    DisposableEffect(owner) {
        val future = ProcessCameraProvider.getInstance(ctx)
        val listener = Runnable {
            try {
                val provider = future.get()
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(executor, object : ImageAnalysis.Analyzer {
                    private val inner = QrAnalyzer { text ->
                        if (!found) {
                            found = true
                            onResult(text)
                        }
                    }
                    override fun analyze(image: ImageProxy) = inner.analyze(image)
                })
                provider.unbindAll()
                provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
            } catch (e: Exception) {
                main.post { status = "Camera error: ${e.message}" }
            }
        }
        future.addListener(listener, ContextCompat.getMainExecutor(ctx))
        onDispose {
            try { future.get().unbindAll() } catch (_: Exception) { }
            try { executor.shutdown() } catch (_: Exception) { }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
            Box(
                Modifier.align(Alignment.Center).size(240.dp)
                    .border(2.dp, Color(0xFFFFB300), RoundedCornerShape(14.dp))
            )
            Column(
                Modifier.align(Alignment.TopCenter).padding(top = 54.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text("QR SCAN", color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp, fontFamily = FontFamily.Monospace)
                Spacer(Modifier.height(6.dp))
                Text(status, color = Color(0xFFB8C2CC), fontSize = 11.sp, fontFamily = FontFamily.Monospace)
            }
            Button(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 36.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1C222A)),
            ) {
                Text(Lang.t("დახურვა", "CLOSE"), color = Color.White, fontSize = 12.sp)
            }
        }
    }
}
