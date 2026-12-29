package dev.rexile.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.Result
import com.google.zxing.common.HybridBinarizer
import dev.rexile.net.Address
import dev.rexile.net.RexLink
import dev.rexile.term.Themes
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---- Reading codes ----

/** Reads codes on the device, with no Google service involved. */
private class CodeReader {
    private val reader = MultiFormatReader().apply { setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)) }

    fun read(source: LuminanceSource): Result? {
        // A terminal with a dark theme shows its code inverted.
        for (s in listOf(source, source.invert())) {
            val r = runCatching { reader.decodeWithState(BinaryBitmap(HybridBinarizer(s))) }.getOrNull()
            reader.reset()
            if (r != null) return r
        }
        return null
    }
}

/** A code in the picture, with its corners as shares of what the screen shows of it, clockwise from its own top left. */
private class Sighted(val text: String, val corners: List<Offset>?)

/** The corners of a code from the middles of its three marks, which lie three and a half squares inside. */
private fun corners(r: Result, place: (Offset) -> Offset): List<Offset>? {
    val (bl, tl, tr) = r.resultPoints?.takeIf { it.size >= 3 }?.take(3)?.map { place(Offset(it.x, it.y)) } ?: return null
    val x = (tr - tl) * 0.14f
    val y = (bl - tl) * 0.14f
    return listOf(tl - x - y, tr + x - y, tr + (bl - tl) + x + y, bl - x + y)
}

private class CodeAnalyzer(private val onSight: (Sighted) -> Unit) : ImageAnalysis.Analyzer {
    private val reader = CodeReader()

    override fun analyze(image: ImageProxy) = image.use {
        val plane = it.planes[0]
        val data = ByteArray(plane.buffer.remaining()).also(plane.buffer::get)
        // Only what the screen shows, so that a code outside it isn't read.
        val crop = it.cropRect
        val r = reader.read(PlanarYUVLuminanceSource(data, plane.rowStride, it.height, crop.left, crop.top, crop.width(), crop.height(), false)) ?: return@use
        val turned = it.imageInfo.rotationDegrees
        onSight(Sighted(r.text, corners(r) { p ->
            val x = p.x / crop.width()
            val y = p.y / crop.height()
            when (turned) { 90 -> Offset(1f - y, x); 180 -> Offset(1f - x, 1f - y); 270 -> Offset(y, 1f - x); else -> Offset(x, y) }
        }))
    }
}

/** A code in a picture from the gallery, such as a screenshot that someone was sent. */
private suspend fun readPicture(context: Context, uri: Uri): String? = withContext(Dispatchers.Default) {
    try {
        val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val most = maxOf(info.size.width, info.size.height)
            if (most > 2_000) d.setTargetSize(info.size.width * 2_000 / most, info.size.height * 2_000 / most)
        }
        val pixels = IntArray(image.width * image.height)
        image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
        CodeReader().read(RGBLuminanceSource(image.width, image.height, pixels))?.text
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

/** Any web address can be in a code. Only Rex's own links, and computers on a tailnet, connect without a second look. */
internal fun fromRex(text: String, link: RexLink) = text.trim().startsWith("rex://") || link is RexLink.Server && runCatching { Address.candidates(link.address) }.getOrDefault(emptyList()).any { it is Address.Web && Address.isTailnet(it.host) }

/** The same local reader from either side of the camera permission prompt. */
@Composable
internal fun rememberCodePicker(reading: (Boolean) -> Unit, onError: (String) -> Unit, onCode: (String) -> Boolean): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val feel = LocalFeel.current
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            reading(true)
            val text = try { readPicture(context, uri) } finally { reading(false) }
            when {
                text == null -> { feel(Feel.Reject); onError("No QR code found. Choose a clear picture of the whole code.") }
                !onCode(text) -> { feel(Feel.Reject); onError("That code isn’t from a Rex server.") }
            }
        }
    }
    return { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
}

// ---- The camera ----

/** The camera for as long as the scanner is on screen. It starts again when the window changes its shape. */
private class Lens(private val context: Context, private val owner: LifecycleOwner, private val onSight: (Sighted) -> Unit, private val onReady: (Camera?) -> Unit) {
    private val executor = Executors.newSingleThreadExecutor()
    private var provider: ProcessCameraProvider? = null
    private var closed = false
    val view = PreviewView(context).apply {
        addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob -> if (r - l != or - ol || b - t != ob - ot) post(::start) }
    }

    init {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            runCatching { future.get() }.onSuccess { provider = it; start() }.onFailure { onReady(null) }
        }, context.mainExecutor)
    }

    fun start() {
        val p = provider ?: return
        // The view port gives the picture that's read the same edges as the one on screen.
        val port = view.viewPort ?: return
        if (closed) return
        val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
        val size = ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(android.util.Size(1_280, 960), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()
        val analysis = ImageAnalysis.Builder().setResolutionSelector(size).setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
        analysis.setAnalyzer(executor, CodeAnalyzer { s -> view.post { if (!closed) onSight(s) } })
        runCatching {
            p.unbindAll()
            val which = listOf(CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA).first(p::hasCamera)
            p.bindToLifecycle(owner, which, UseCaseGroup.Builder().setViewPort(port).addUseCase(preview).addUseCase(analysis).build())
        }.onSuccess { onReady(it) }.onFailure { onReady(null) }
    }

    fun close() {
        closed = true
        provider?.unbindAll()
        executor.shutdown()
    }
}

// ---- The screen ----

private enum class Eye { Asking, Refused, Missing, Broken, Open }

@Composable
fun ScannerScreen(c: Controller) {
    // It's dark here in every theme.
    val dark = remember { Tokens(Themes.builtIn[0]) }
    CompositionLocalProvider(LocalTokens provides dark, androidx.compose.material3.LocalContentColor provides Color.White) { Scanning(c) }
}

@Composable
private fun Scanning(c: Controller) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val feel = LocalFeel.current
    val moving = animated()
    fun allowed() = context.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    val any = remember { context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY) }
    var granted by remember { mutableStateOf(allowed()) }
    var refused by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    var broken by remember { mutableStateOf(false) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    var lit by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf<String?>(null) }
    var seen by remember { mutableStateOf<Sighted?>(null) }
    var sightings by remember { mutableIntStateOf(0) }
    var done by remember { mutableStateOf(false) }
    var reading by remember { mutableStateOf(false) }
    var late by remember { mutableStateOf(false) }
    val eye = if (!any) Eye.Missing else if (!granted) (if (refused) Eye.Refused else Eye.Asking) else if (broken) Eye.Broken else Eye.Open

    fun take(text: String): Boolean {
        if (done || c.current !is Screen.Scanner) return true
        val link = RexLink.parse(text) ?: return false
        wrong = null
        done = true
        feel(Feel.Confirm)
        scope.launch {
            // Long enough to see that it caught the code.
            if (moving) delay(560)
            if (c.current is Screen.Scanner) {
                if (link is RexLink.Session) c.back()
                c.handle(link, scanned = fromRex(text, link))
            }
        }
        return true
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it; refused = !it }
    val pick = rememberCodePicker({ reading = it; if (it) wrong = null }, { wrong = it }, ::take)
    LaunchedEffect(Unit) { if (any && !granted && !refused) ask.launch(Manifest.permission.CAMERA) }
    LifecycleResumeEffect(Unit) {
        // It may have been allowed in Android's settings meanwhile. The light goes out with the camera.
        granted = allowed()
        lit = false
        onPauseOrDispose {}
    }
    // A code that isn't Rex's says so for a moment, and the scanner goes on.
    LaunchedEffect(wrong) { if (wrong != null) { delay(3_500); wrong = null } }
    // The corners let go of a code that's out of sight.
    LaunchedEffect(sightings) { if (seen != null) { delay(500); if (!done) seen = null } }
    LaunchedEffect(eye, sightings) { late = false; if (eye == Eye.Open) { delay(9_000); late = true } }
    // White icons over the picture, whatever the app's own mode is.
    StatusBarStyle(c, dark = true)

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val beside = maxWidth > maxHeight && maxWidth >= 540.dp
        val lens = if (eye == Eye.Open || eye == Eye.Broken) {
            remember {
                Lens(context, owner, { s ->
                    if (done || reading || c.current !is Screen.Scanner) return@Lens
                    seen = s
                    sightings++
                    if (!take(s.text) && wrong == null) { feel(Feel.Reject); wrong = "That code isn’t from a Rex server" }
                }) { camera = it; broken = it == null }
            }
        } else null
        if (lens != null) {
            DisposableEffect(lens) { onDispose { lens.close() } }
            if (eye == Eye.Open) {
                AndroidView({ lens.view }, Modifier.fillMaxSize())
                Finder(seen?.corners, wrong != null, done, beside)
            }
        }

        val canAsk = (context as? Activity)?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == true
        val blind = @Composable {
            Blind(eye, canAsk) {
                when {
                    eye == Eye.Broken -> { broken = false; lens?.start() }
                    canAsk -> ask.launch(Manifest.permission.CAMERA)
                    else -> context.startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                }
            }
        }

        val glass = Color.Black.copy(alpha = 0.5f)
        Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().safeDrawingPadding().padding(12.dp), Arrangement.SpaceBetween) {
            RoundButton(Glyphs.Close, "Close", { c.back() }, size = 46.dp, container = glass, tint = Color.White)
            if (eye == Eye.Open && camera?.cameraInfo?.hasFlashUnit() == true) RoundButton(
                if (lit) Glyphs.ZapOff else Glyphs.Zap, if (lit) "Turn the light off" else "Turn the light on",
                { lit = !lit; feel(if (lit) Feel.On else Feel.Off); camera?.cameraControl?.enableTorch(lit) }, size = 46.dp, container = if (lit) Color.White else glass, tint = if (lit) Color.Black else Color.White,
            )
        }
        val large = LocalDensity.current.fontScale > 1.35f
        val stack = large || beside || maxWidth < 370.dp
        val inset = if (beside || maxWidth < 360.dp) 12.dp else 20.dp
        if (beside && eye != Eye.Open) Box(
            Modifier.align(Alignment.CenterStart).fillMaxWidth(0.58f).safeDrawingPadding().padding(top = 66.dp).verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.Center,
        ) { blind() }
        val controls = when {
            beside -> Modifier.align(Alignment.CenterEnd).fillMaxWidth(0.42f).safeDrawingPadding().padding(top = 66.dp)
            eye == Eye.Open -> Modifier.align(Alignment.BottomCenter).safeDrawingPadding().heightIn(max = maxHeight * 0.45f)
            else -> Modifier.align(Alignment.Center).safeDrawingPadding().padding(top = 66.dp)
        }
        Column(
            controls.widthIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(horizontal = inset).padding(bottom = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (!beside && eye != Eye.Open) blind()
            if (eye == Eye.Open || wrong != null || reading || done) Column(
                Modifier.shake(wrong).clip(RoundedCornerShape(24.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 20.dp, vertical = 14.dp).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Swap(if (done) "Got it" else if (reading) "Reading the picture…" else wrong ?: if (late) "Move closer and keep all four corners in view." else "Scan the code on your computer", from = 0.96f) { Text(it, color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.titleSmall) }
                if (eye == Eye.Open && !done && !large && !reading) Text("rex server tailscale pair", Modifier.padding(top = 4.dp), color = Color.White.copy(alpha = 0.82f), style = MaterialTheme.typography.bodySmall.copy(fontFamily = LocalMono.current))
            }
            FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = if (stack) 1 else 2, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Other(Glyphs.Image, "From a picture", Modifier.weight(1f)) { if (!done && !reading) pick() }
                Other(Glyphs.Keyboard, "Enter an address", Modifier.weight(1f)) {
                    val open = c.setup
                    c.back()
                    if (open != null) { open.way = ConnectWay.Address; open.problem = null } else c.push(Screen.HostEditor(null))
                }
            }
        }
    }
}

/** The other ways to get a code in. */
@Composable
private fun Other(icon: ImageVector, text: String, modifier: Modifier, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val tap = LocalTap.current
    Row(
        modifier.springy(source, 0.95f).clip(CircleShape).background(Color.Black.copy(alpha = 0.5f)).border(0.75.dp, Color.White.copy(alpha = 0.2f), CircleShape).clickable(source, LocalIndication.current, role = Role.Button) { tap(false); onClick() }.heightIn(min = 50.dp).padding(horizontal = 12.dp, vertical = 6.dp),
        Arrangement.Center, Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(17.dp), tint = Color.White)
        Text(text, Modifier.padding(start = 9.dp), color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge.copy(fontSize = MaterialTheme.typography.bodyMedium.fontSize))
    }
}

/** What there is instead of a picture, and what to do about it. */
@Composable
private fun Blind(eye: Eye, canAsk: Boolean, onFix: () -> Unit) {
    Column(
        Modifier.padding(horizontal = 18.dp).padding(bottom = 14.dp).widthIn(max = 380.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (roomHeight() >= 480.dp) Mascot(if (roomHeight() < 720.dp) 76.dp else 104.dp, lively = true, mood = if (eye == Eye.Asking) Mood.Curious else Mood.Worried)
        Text(
            when (eye) { Eye.Missing -> "There’s no camera here"; Eye.Broken -> "The camera isn’t available"; Eye.Refused -> "Camera access is off"; else -> "Point the camera at the code" },
            Modifier.padding(top = 22.dp).semantics { heading() }, color = Color.White, textAlign = TextAlign.Center, style = MaterialTheme.typography.headlineSmall,
        )
        Text(
            when (eye) {
                Eye.Missing -> "You can still use a picture of the code, or enter the address of your computer."
                Eye.Broken -> "Another app may be using it. Close that one and try again."
                else -> "Rexile uses the camera only for this. It reads the code on the phone, and keeps no picture."
            }, Modifier.padding(top = 8.dp), color = Color.White.copy(alpha = 0.72f), textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
        )
        if (eye == Eye.Broken) BigButton("Try again", onFix, Modifier.padding(top = 22.dp))
        if (eye == Eye.Refused) BigButton(if (canAsk) "Allow the camera" else "Open Android’s settings", onFix, Modifier.padding(top = 22.dp))
    }
}

/**
 * Four corners around a clear window, with the rest of the picture dimmed. They take hold of a code that comes into
 * sight, whatever way it's turned, and stay on it once it's the right one.
 */
@Composable
private fun Finder(found: List<Offset>?, wrong: Boolean, done: Boolean, beside: Boolean) = BoxWithConstraints(Modifier.fillMaxSize().clearAndSetSemantics {}) {
    val moving = animated()
    val open = remember { Animatable(if (moving) 0f else 1f) }
    LaunchedEffect(Unit) { open.animateTo(1f, spring(0.62f, 220f)) }
    val tint by animateColorAsState(if (done) Color(0xFF8EE6B0) else if (wrong) Color(0xFFFFB4A8) else Color.White, moving(Motion.tint()), label = "corners")
    val caught = animateFloatAsState(if (done) 1f else 0f, moving(spring(0.5f, 420f)), label = "caught")
    val w = constraints.maxWidth.toFloat()
    val h = constraints.maxHeight.toFloat()
    val side = with(LocalDensity.current) { if (beside) minOf(h * 0.62f, w * 0.4f) else minOf(w * 0.7f, h * 0.42f, 320.dp.toPx()) }
    val middle = if (beside) Offset(w * 0.32f, h * 0.5f) else Offset(w / 2, h * 0.41f)
    val rest = listOf(Offset(-1f, -1f), Offset(1f, -1f), Offset(1f, 1f), Offset(-1f, 1f)).map { middle + it * (side / 2) }
    // The code may lie turned. Its corners go to the nearest ones of the window, so that they never cross.
    val goal = found?.map { Offset(it.x * w, it.y * h) }?.let { q -> val first = q.indices.minBy { (q[it] - rest[0]).getDistance() }; List(4) { q[(first + it) % 4] } } ?: rest
    val at = goal.map { animateOffsetAsState(it, moving(spring(0.68f, 340f)), label = "corner") }
    val shape = remember { Path() }
    Canvas(Modifier.fillMaxSize()) {
        val k = open.value
        val mid = at.fold(Offset.Zero) { a, p -> a + p.value } / 4f
        val pad = 10.dp.toPx() * (if (found != null || done) 1f else 0f)
        val p = at.map { v -> val o = v.value; val d = o - mid; mid + d * (0.86f + 0.14f * k) + d / d.getDistance().coerceAtLeast(1f) * pad }
        fun toward(i: Int, j: Int, by: Float) = lerp(p[i], p[j], (by / (p[j] - p[i]).getDistance().coerceAtLeast(1f)).coerceAtMost(0.45f))
        val r = minOf(34.dp.toPx(), (p[1] - p[0]).getDistance() * 0.2f)
        shape.reset()
        for (i in 0..3) {
            val a = toward(i, (i + 3) % 4, r)
            val b = toward(i, (i + 1) % 4, r)
            if (i == 0) shape.moveTo(a.x, a.y) else shape.lineTo(a.x, a.y)
            shape.quadraticTo(p[i].x, p[i].y, b.x, b.y)
        }
        shape.close()
        clipPath(shape, ClipOp.Difference) { drawRect(Color.Black, alpha = 0.52f * k.coerceIn(0f, 1f)) }
        val got = caught.value
        if (got > 0.01f) drawPath(shape, tint, alpha = 0.22f * got.coerceIn(0f, 1f))
        val arm = r + minOf(26.dp.toPx(), (p[1] - p[0]).getDistance() * 0.14f)
        for (i in 0..3) {
            val a0 = toward(i, (i + 3) % 4, arm); val a = toward(i, (i + 3) % 4, r)
            val b0 = toward(i, (i + 1) % 4, arm); val b = toward(i, (i + 1) % 4, r)
            shape.reset()
            shape.moveTo(a0.x, a0.y); shape.lineTo(a.x, a.y); shape.quadraticTo(p[i].x, p[i].y, b.x, b.y); shape.lineTo(b0.x, b0.y)
            drawPath(shape, tint, style = Stroke(4.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round), alpha = k.coerceIn(0f, 1f))
        }
        if (got > 0.01f) {
            val s = 27.dp.toPx() * got
            drawCircle(tint, s, mid)
            shape.reset()
            shape.moveTo(mid.x - s * 0.38f, mid.y + s * 0.03f); shape.lineTo(mid.x - s * 0.1f, mid.y + s * 0.3f); shape.lineTo(mid.x + s * 0.4f, mid.y - s * 0.27f)
            drawPath(shape, Color(0xFF0D1117), style = Stroke(4.dp.toPx() * got, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}
