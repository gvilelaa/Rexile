package dev.rexile.ui

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import dev.rexile.net.RexLink
import java.util.concurrent.Executors

/** Reads codes on the device, with no Google service involved. */
private class QrAnalyzer(private val onText: (String) -> Unit) : ImageAnalysis.Analyzer {
    private val reader = MultiFormatReader().apply { setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)) }

    override fun analyze(image: ImageProxy) = image.use {
        val plane = it.planes[0]
        val data = ByteArray(plane.buffer.remaining()).also(plane.buffer::get)
        val source = PlanarYUVLuminanceSource(data, plane.rowStride, it.height, 0, 0, it.width, it.height, false)
        // A terminal with a dark theme shows its code inverted.
        for (s in listOf(source, source.invert())) {
            val r = runCatching { reader.decodeWithState(BinaryBitmap(HybridBinarizer(s))) }.getOrNull()
            reader.reset()
            if (r != null) return@use onText(r.text)
        }
    }
}

@Composable
fun ScannerScreen(c: Controller) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var granted by remember { mutableStateOf(context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    var hint by remember { mutableStateOf("On your computer, open Rex and choose Pair Device with QR Code, or run\nrex server tailscale pair") }
    var done by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (granted) {
            val executor = remember { Executors.newSingleThreadExecutor() }
            DisposableEffect(Unit) { onDispose { executor.shutdown() } }
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).also { pv ->
                        val future = ProcessCameraProvider.getInstance(ctx)
                        future.addListener({
                            val provider = future.get()
                            val preview = Preview.Builder().build().also { it.surfaceProvider = pv.surfaceProvider }
                            val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                            analysis.setAnalyzer(executor, QrAnalyzer { text ->
                                pv.post {
                                    if (done) return@post
                                    val link = RexLink.parse(text)
                                    if (link == null) hint = "That code isn't from a Rex server." else {
                                        done = true
                                        provider.unbindAll()
                                        c.handle(link)
                                    }
                                }
                            })
                            runCatching {
                                provider.unbindAll()
                                provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                            }.onFailure { hint = "This device's camera isn't available. Enter the address instead." }
                        }, ctx.mainExecutor)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            Box(Modifier.align(Alignment.Center).size(250.dp).border(3.dp, Color.White.copy(alpha = 0.9f), RoundedCornerShape(32.dp)))
        }
        RoundButton(Icons.Rounded.Close, "Close", { c.back() }, Modifier.align(Alignment.TopStart).statusBarsPadding().padding(14.dp), container = Color.Black.copy(alpha = 0.5f), tint = Color.White)
        Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(if (granted) hint else "Rexile uses the camera only to read pairing codes.", color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
            if (!granted) Button({ ask.launch(Manifest.permission.CAMERA) }, Modifier.padding(top = 14.dp)) { Text("Allow camera") }
            TextButton({ c.back(); c.push(Screen.HostEditor(null)) }, Modifier.padding(top = 6.dp)) { Text("Enter an address instead", color = Color.White) }
        }
    }
}
