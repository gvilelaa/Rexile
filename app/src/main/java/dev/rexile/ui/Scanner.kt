package dev.rexile.ui

import android.Manifest
import android.content.pm.PackageManager
import android.content.Intent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.rexile.net.Address
import kotlinx.coroutines.delay
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
import dev.rexile.term.Themes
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
    fun allowed() = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(allowed()) }
    var refused by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf<String?>(null) }
    var done by remember { mutableStateOf(false) }
    val tap = rememberTap(c)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it; refused = !it }
    LaunchedEffect(Unit) { if (!granted) ask.launch(Manifest.permission.CAMERA) }
    LifecycleResumeEffect(Unit) {
        // It may have been allowed in Android's settings meanwhile.
        granted = allowed()
        onPauseOrDispose {}
    }
    // A code that isn't Rex's says so for a moment, and the scanner goes on.
    LaunchedEffect(wrong) { if (wrong != null) { delay(3_000); wrong = null } }
    // White icons over the picture, whatever the app's own mode is.
    StatusBarStyle(c, dark = true)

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
                                    if (link == null) wrong = "That code isn't from a Rex server" else {
                                        done = true
                                        tap(true)
                                        provider.unbindAll()
                                        c.handle(link, scanned = fromRex(text, link))
                                    }
                                }
                            })
                            runCatching {
                                provider.unbindAll()
                                provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                            }.onFailure { wrong = "This device's camera isn't available" }
                        }, ctx.mainExecutor)
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
            Finder(wrong != null)
        } else Column(Modifier.align(Alignment.Center).padding(horizontal = 32.dp).widthIn(max = 380.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Mascot(120.dp, lively = true)
            Text("Point the camera at the code", Modifier.padding(top = 22.dp).semantics { heading() }, color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.headlineSmall)
            Text("Rexile uses the camera only for this. It reads the code on the phone, and keeps no picture.", Modifier.padding(top = 8.dp), color = Color.White.copy(alpha = 0.72f), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
            // It's dark here in every theme.
            if (refused) CompositionLocalProvider(LocalTokens provides remember { Tokens(Themes.builtIn[0]) }) { BigButton("Open Android's settings", {
                context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.fromParts("package", context.packageName, null)))
            }, Modifier.padding(top = 22.dp)) }
        }
        RoundButton(Glyphs.Close, "Close", { c.back() }, Modifier.align(Alignment.TopStart).safeDrawingPadding().padding(12.dp), size = 44.dp, container = Color.Black.copy(alpha = 0.5f), tint = Color.White)
        Column(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(horizontal = 24.dp).padding(bottom = 12.dp).widthIn(max = 420.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (granted) Column(Modifier.clip(RoundedCornerShape(24.dp)).background(Color.Black.copy(alpha = 0.55f)).padding(horizontal = 20.dp, vertical = 14.dp).semantics { liveRegion = LiveRegionMode.Polite }, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(wrong ?: "Scan the code on your computer", color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleSmall)
                Text("rex server tailscale pair", Modifier.padding(top = 3.dp), color = Color.White.copy(alpha = 0.75f), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
            TextButton({
                val open = c.setup
                c.back()
                if (open != null) open.way = ConnectWay.Address else c.push(Screen.HostEditor(null))
            }, Modifier.padding(top = 6.dp).heightIn(min = 48.dp)) { Text("Enter an address instead", color = Color.White, style = MaterialTheme.typography.labelLarge) }
        }
    }
}

/** Any web address can be in a code. Only Rex's own links, and computers on a tailnet, connect without a second look. */
private fun fromRex(text: String, link: RexLink) = text.trim().startsWith("rex://") || link is RexLink.Server && runCatching { Address.candidates(link.address) }.getOrDefault(emptyList()).any { it is Address.Web && Address.isTailnet(it.host) }

/** Four corners around a clear window, with the rest of the picture dimmed. They close in for a moment at a wrong code. */
@Composable
private fun Finder(wrong: Boolean) {
    val moving = animated()
    val open = remember { Animatable(if (moving) 0f else 1f) }
    LaunchedEffect(Unit) { open.animateTo(1f, spring(0.62f, 220f)) }
    val color by animateColorAsState(if (wrong) Color(0xFFFFB4A8) else Color.White, label = "corners")
    val squeeze by animateFloatAsState(if (wrong && moving) 0.94f else 1f, spring(0.4f, 500f), label = "squeeze")
    Canvas(Modifier.fillMaxSize().clearAndSetSemantics {}) {
        val side = minOf(size.width * 0.68f, size.height * 0.5f, 300.dp.toPx()) * (0.86f + 0.14f * open.value) * squeeze
        val at = Offset(center.x - side / 2, center.y - side / 2 - 30.dp.toPx())
        val r = 34.dp.toPx()
        val window = Path().apply { addRoundRect(RoundRect(Rect(at, Size(side, side)), CornerRadius(r))) }
        clipPath(window, ClipOp.Difference) { drawRect(Color.Black, alpha = 0.5f * open.value.coerceIn(0f, 1f)) }
        val arm = 26.dp.toPx()
        val corner = Path().apply {
            moveTo(at.x, at.y + r + arm)
            lineTo(at.x, at.y + r)
            quadraticTo(at.x, at.y, at.x + r, at.y)
            lineTo(at.x + r + arm, at.y)
        }
        repeat(4) { i -> rotate(90f * i, Offset(at.x + side / 2, at.y + side / 2)) { drawPath(corner, color, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round)) } }
    }
}
