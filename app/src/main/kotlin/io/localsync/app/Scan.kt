package io.localsync.app

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.TorchState
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

@Composable
fun ScanScreen(onClose: () -> Unit, onResult: (String) -> Unit) {
    val ctx = LocalContext.current
    var hasCam by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasCam = it }
    LaunchedEffect(Unit) { if (!hasCam) permLauncher.launch(Manifest.permission.CAMERA) }

    val done = remember { AtomicBoolean(false) }
    var flashOn by remember { mutableStateOf(false) }
    var paused by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }

    val galleryLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        picking = false
        if (uri == null) return@rememberLauncherForActivityResult
        val text = runCatching { decodeFromUri(ctx, uri) }.getOrNull()
        if (text.isNullOrBlank()) {
            UiState.toast.value = S(R.string.scan_no_code_in_image)
        } else {
            done.set(true)
            onResult(text)
        }
    }

    Surface(color = Color.Black, modifier = Modifier.fillMaxSize()) {
        BackHandler { onClose() }

        BoxWithConstraints(
            Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.statusBars)
                .windowInsetsPadding(WindowInsets.navigationBars)
        ) {
            val frame = minOf(maxWidth, maxHeight) * 0.72f

            if (hasCam) {
                CameraPreview(
                    modifier = Modifier.fillMaxSize(),
                    paused = paused || done.get(),
                    onTorchChanged = { flashOn = it },
                    controllerRef = { c -> cameraCtl = c },
                    onCode = { text ->
                        if (done.compareAndSet(false, true)) onResult(text)
                    }
                )
            } else {
                Box(Modifier.fillMaxSize().background(Color(0xFF0B0E13)), contentAlignment = Alignment.Center) {
                    Text(S(R.string.scan_need_camera), color = Color(0xFF8B95A5),
                        textAlign = TextAlign.Center, modifier = Modifier.padding(32.dp))
                }
            }

            ScanMask(frameDp = frame, scanning = hasCam && !paused && !done.get())

            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RoundIconBtn(icon = LsIcons.Close, desc = S(R.string.action_cancel)) { onClose() }
                Spacer(Modifier.weight(1f))
                Text(
                    S(R.string.scan_prompt),
                    color = Color.White.copy(alpha = 0.92f),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.size(44.dp))
            }

            Column(
                Modifier.fillMaxWidth().align(Alignment.BottomCenter).padding(bottom = 40.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    S(R.string.scan_hint_frame),
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 12.5.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 32.dp)
                )
                Spacer(Modifier.height(22.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                    RoundIconBtn(
                        icon = if (flashOn) LsIcons.FlashOn else LsIcons.FlashOff,
                        desc = S(R.string.scan_torch),
                        active = flashOn
                    ) { cameraCtl?.cameraControl?.enableTorch(!flashOn) }

                    RoundIconBtn(icon = LsIcons.Gallery, desc = S(R.string.scan_from_image), active = false) {
                        picking = true
                        galleryLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                }
                if (picking) {
                    Spacer(Modifier.height(18.dp))
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = Color.White)
                }
            }
        }
    }
}

private var cameraCtl: androidx.camera.core.Camera? = null

@Composable
private fun RoundIconBtn(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    desc: String,
    active: Boolean = false,
    onClick: () -> Unit
) {
    IconButton(
        onClick = onClick,
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .background(if (active) Color.White.copy(alpha = 0.92f) else Color.Black.copy(alpha = 0.42f))
    ) {
        Icon(
            icon, desc,
            tint = if (active) Color(0xFF0B0E13) else Color.White,
            modifier = Modifier.size(21.dp)
        )
    }
}

@Composable
private fun ScanMask(frameDp: androidx.compose.ui.unit.Dp, scanning: Boolean) {
    var phase by remember { mutableStateOf(0f) }
    LaunchedEffect(scanning) {
        if (!scanning) return@LaunchedEffect
        var up = true
        while (true) {
            kotlinx.coroutines.delay(16)
            phase = if (up) (phase + 0.012f).coerceAtMost(1f) else (phase - 0.012f).coerceAtLeast(0f)
            if (phase >= 1f) up = false
            if (phase <= 0f) up = true
        }
    }
    val dim by animateFloatAsState(if (scanning) 1f else 0.55f, label = "dim")

    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
            .drawWithContent {
                drawContent()
                val s = frameDp.toPx()
                val left = (size.width - s) / 2f
                val top = (size.height - s) / 2f
                drawRect(Color.Black.copy(alpha = 0.62f * dim))
                drawRect(
                    Color.Black,
                    topLeft = Offset(left, top),
                    size = Size(s, s),
                    blendMode = BlendMode.Clear
                )
                drawRect(
                    Color.White.copy(alpha = 0.28f),
                    topLeft = Offset(left, top),
                    size = Size(s, s),
                    style = Stroke(width = 1.5.dp.toPx())
                )
                val arm = s * 0.13f
                val w = 3.dp.toPx()
                val c = Color.White.copy(alpha = 0.95f)
                fun corner(x: Float, y: Float, dx: Float, dy: Float) {
                    drawLine(c, Offset(x, y), Offset(x + dx, y), strokeWidth = w)
                    drawLine(c, Offset(x, y), Offset(x, y + dy), strokeWidth = w)
                }
                corner(left, top, arm, arm)
                corner(left + s, top, -arm, arm)
                corner(left, top + s, arm, -arm)
                corner(left + s, top + s, -arm, -arm)
                if (scanning) {
                    val y = top + s * phase
                    drawLine(
                        Color(0xFF4C8DFF).copy(alpha = 0.85f),
                        Offset(left + 4.dp.toPx(), y),
                        Offset(left + s - 4.dp.toPx(), y),
                        strokeWidth = 2.dp.toPx()
                    )
                }
            }
    )
}

@Composable
private fun CameraPreview(
    modifier: Modifier,
    paused: Boolean,
    onTorchChanged: (Boolean) -> Unit,
    controllerRef: (androidx.camera.core.Camera?) -> Unit,
    onCode: (String) -> Unit
) {
    val ctx = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current
    val executor = remember { Executors.newSingleThreadExecutor() }
    val reader = remember {
        MultiFormatReader().apply {
            setHints(
                mapOf(
                    DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                    DecodeHintType.TRY_HARDER to true
                )
            )
        }
    }
    val busy = remember { AtomicBoolean(false) }
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    var pausedState by remember { mutableStateOf(paused) }
    pausedState = paused

    DisposableEffect(Unit) {
        onDispose { runCatching { executor.shutdown() } }
    }

    AndroidView(
        modifier = modifier,
        factory = { c ->
            PreviewView(c).apply {
                scaleType = PreviewView.ScaleType.FILL_CENTER
                implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            }
        },
        update = { view ->
            val fut = ProcessCameraProvider.getInstance(ctx)
            fut.addListener({
                val p = runCatching { fut.get() }.getOrNull() ?: return@addListener
                if (provider === p) return@addListener
                provider = p

                val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                analysis.setAnalyzer(executor) { img ->
                    if (pausedState || busy.getAndSet(true)) { img.close(); return@setAnalyzer }
                    try {
                        val text = decodeFrame(img, reader)
                        if (!text.isNullOrBlank()) onCode(text)
                    } finally {
                        img.close()
                        busy.set(false)
                    }
                }

                runCatching {
                    p.unbindAll()
                    val cam = p.bindToLifecycle(
                        lifecycle, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis
                    )
                    controllerRef(cam)
                    cam.cameraInfo.torchState.observe(lifecycle) { st ->
                        onTorchChanged(st == TorchState.ON)
                    }
                }
            }, ContextCompat.getMainExecutor(ctx))
        }
    )
}

private fun decodeFrame(img: ImageProxy, reader: MultiFormatReader): String? {
    val plane = img.planes.firstOrNull() ?: return null
    val buf = plane.buffer
    val data = ByteArray(buf.remaining()).also { buf.get(it) }
    val w = img.width
    val h = img.height
    val rot = img.imageInfo.rotationDegrees

    val rotated: ByteArray
    var rw = w
    var rh = h
    when (rot) {
        90, 270 -> {
            rotated = rotateY90(data, w, h, counterClockwise = rot == 270)
            rw = h; rh = w
        }
        else -> rotated = data
    }
    val src = PlanarYUVLuminanceSource(rotated, rw, rh, 0, 0, rw, rh, false)
    return runCatching {
        reader.decodeWithState(BinaryBitmap(HybridBinarizer(src))).text
    }.getOrNull().also { runCatching { reader.reset() } }
}

private fun rotateY90(src: ByteArray, w: Int, h: Int, counterClockwise: Boolean): ByteArray {
    val out = ByteArray(src.size)
    if (counterClockwise) {
        for (y in 0 until h) {
            val srcRow = y * w
            for (x in 0 until w) {
                out[(w - 1 - x) * h + y] = src[srcRow + x]
            }
        }
    } else {
        for (y in 0 until h) {
            val srcRow = y * w
            for (x in 0 until w) {
                out[x * h + (h - 1 - y)] = src[srcRow + x]
            }
        }
    }
    return out
}

private fun decodeFromUri(ctx: android.content.Context, uri: Uri): String? {
    val bmp0 = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return null
    val maxSide = 1400
    val scale = minOf(1f, maxSide.toFloat() / maxOf(bmp0.width, bmp0.height))
    val bmp = if (scale < 1f) {
        Bitmap.createScaledBitmap(bmp0, (bmp0.width * scale).toInt(), (bmp0.height * scale).toInt(), true)
    } else bmp0

    val px = IntArray(bmp.width * bmp.height)
    bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
    val lum = ByteArray(px.size)
    for (i in px.indices) {
        val p = px[i]
        lum[i] = ((((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8).toByte()
    }
    val src = PlanarYUVLuminanceSource(lum, bmp.width, bmp.height, 0, 0, bmp.width, bmp.height, false)
    val reader = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
            DecodeHintType.TRY_HARDER to true))
    }
    return runCatching { reader.decodeWithState(BinaryBitmap(HybridBinarizer(src))).text }.getOrNull()
}
