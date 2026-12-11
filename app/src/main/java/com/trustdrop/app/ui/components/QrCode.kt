package com.trustdrop.app.ui.components

import android.Manifest
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.util.Size as AndroidSize
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.FlashlightOff
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.GlobalHistogramBinarizer
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.trustdrop.app.ui.theme.TrustDropColors
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Bitcord's rounded-module QR code renderer powered by ZXing.
 */
@Composable
fun QrCode(
    content: String,
    modifier: Modifier = Modifier,
    size: Dp = 188.dp,
    foreground: Color = Color.Black,
    background: Color = Color.White,
    quietZone: Dp = 14.dp,
) {
    val qrBitmap = remember(content, foreground, background) {
        encodeQrBitmap(content, foreground.toArgb(), background.toArgb())
    }

    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(20.dp))
            .background(background)
            .padding(quietZone)
            .semantics { contentDescription = "QR Code" },
    ) {
        if (qrBitmap != null) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val side = this.size.minDimension.toInt().coerceAtLeast(1)
                drawImage(
                    image = qrBitmap,
                    dstSize = IntSize(side, side),
                    filterQuality = FilterQuality.None,
                )
            }
        }
    }
}

private fun encodeQrBitmap(
    content: String,
    fgArgb: Int,
    bgArgb: Int,
): ImageBitmap? {
    val matrix = encodeQrMatrix(content) ?: return null
    val w = matrix.width
    val h = matrix.height
    if (w <= 0 || h <= 0) return null
    val pixels = IntArray(w * h)
    for (y in 0 until h) {
        val rowOffset = y * w
        for (x in 0 until w) {
            pixels[rowOffset + x] = if (matrix.get(x, y)) fgArgb else bgArgb
        }
    }
    return android.graphics.Bitmap.createBitmap(pixels, w, h, android.graphics.Bitmap.Config.ARGB_8888)
        .asImageBitmap()
}

private fun encodeQrMatrix(content: String): BitMatrix? {
    if (content.isBlank()) return null
    return runCatching {
        QRCodeWriter().encode(
            content,
            BarcodeFormat.QR_CODE,
            0,
            0,
            mapOf(
                EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                EncodeHintType.MARGIN to 2,
                EncodeHintType.CHARACTER_SET to "UTF-8",
            ),
        )
    }.getOrNull()
}

private tailrec fun Context.findComponentActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.findComponentActivity()
    else -> null
}

/**
 * Live CameraX + ZXing QR scanner viewfinder with runtime camera permission request,
 * real torch control, and manual payload entry fallback.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QrScannerPanel(
    prompt: String = "Align a TrustDrop peer or Android TV QR code inside the camera frame",
    codePlaceholder: String = "TD-XXXX-XXXX or trustdrop://...",
    primaryActionLabel: String = "Connect QR Payload",
    quickSamples: List<Pair<String, String>> = emptyList(),
    onPayloadDetected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isInspection = LocalInspectionMode.current
    val activity = remember(context) { context.findComponentActivity() }
    val latestOnDetected by rememberUpdatedState(onPayloadDetected)

    var hasCameraPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var permissionRequested by remember { mutableStateOf(false) }
    var torchEnabled by remember { mutableStateOf(false) }
    var manualPayload by remember { mutableStateOf("") }
    var boundCamera by remember { mutableStateOf<Camera?>(null) }

    val haptics = LocalHapticFeedback.current
    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasCameraPermission = granted
        if (!granted) {
            cameraError = "Camera permission is needed to scan QR codes"
        } else {
            cameraError = null
        }
    }

    LaunchedEffect(Unit) {
        if (!isInspection && !hasCameraPermission && activity != null) {
            permissionRequested = true
            runCatching { cameraLauncher.launch(Manifest.permission.CAMERA) }
        }
    }

    LaunchedEffect(torchEnabled, boundCamera) {
        runCatching { boundCamera?.cameraControl?.enableTorch(torchEnabled) }
    }

    val pulse = rememberInfiniteTransition(label = "qrScanBeam")
    val beamFraction by pulse.animateFloat(
        initialValue = 0.14f,
        targetValue = 0.86f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1750, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "qrBeamPos",
    )

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(228.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(
                    Brush.verticalGradient(
                        listOf(
                            Color(0xFF0A0F1A),
                            if (torchEnabled) Color(0xFF1F2B47) else Color(0xFF121A2B),
                        ),
                    ),
                )
                .border(
                    width = 1.dp,
                    color = TrustDropColors.AccentSoft.copy(alpha = if (torchEnabled) 0.55f else 0.30f),
                    shape = RoundedCornerShape(24.dp),
                ),
        ) {
            if (!isInspection && hasCameraPermission && activity != null) {
                LiveCameraPreview(
                    modifier = Modifier.fillMaxSize(),
                    onCameraBound = { cam -> boundCamera = cam },
                    onCameraError = { msg -> cameraError = msg },
                    onQrDecoded = { decoded ->
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        latestOnDetected(decoded)
                    },
                )
            }

            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val pad = w * 0.13f
                val corner = w * 0.12f
                val stroke = 3.2.dp.toPx()
                val bracketColor = if (torchEnabled) Color.White else TrustDropColors.AccentSoft

                val step = w / 4f
                for (i in 1..3) {
                    val p = step * i
                    drawLine(Color.White.copy(alpha = 0.06f), Offset(p, 0f), Offset(p, h), 1f)
                    drawLine(Color.White.copy(alpha = 0.06f), Offset(0f, p), Offset(w, p), 1f)
                }

                // Four corner reticle brackets
                drawLine(bracketColor, Offset(pad, pad), Offset(pad + corner, pad), stroke, StrokeCap.Round)
                drawLine(bracketColor, Offset(pad, pad), Offset(pad, pad + corner), stroke, StrokeCap.Round)
                drawLine(bracketColor, Offset(w - pad - corner, pad), Offset(w - pad, pad), stroke, StrokeCap.Round)
                drawLine(bracketColor, Offset(w - pad, pad), Offset(w - pad, pad + corner), stroke, StrokeCap.Round)
                drawLine(bracketColor, Offset(pad, h - pad - corner), Offset(pad, h - pad), stroke, StrokeCap.Round)
                drawLine(bracketColor, Offset(pad, h - pad), Offset(pad + corner, h - pad), stroke, StrokeCap.Round)
                drawLine(bracketColor, Offset(w - pad - corner, h - pad), Offset(w - pad, h - pad), stroke, StrokeCap.Round)
                drawLine(bracketColor, Offset(w - pad, h - pad - corner), Offset(w - pad, h - pad), stroke, StrokeCap.Round)

                // Animated scan laser & glow trail
                val y = h * beamFraction
                val glowTop = (y - 20.dp.toPx()).coerceAtLeast(pad)
                val glowBottom = (y + 20.dp.toPx()).coerceAtMost(h - pad)
                drawRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color.Transparent,
                            TrustDropColors.AccentSoft.copy(alpha = 0.28f),
                            Color.Transparent,
                        ),
                        startY = glowTop,
                        endY = glowBottom,
                    ),
                    topLeft = Offset(pad, glowTop),
                    size = Size(w - pad * 2f, (glowBottom - glowTop).coerceAtLeast(1f)),
                )
                drawLine(
                    color = TrustDropColors.AccentSoft,
                    start = Offset(pad, y),
                    end = Offset(w - pad, y),
                    strokeWidth = 2.2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            // Top viewfinder status & torch controls
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp)
                    .align(Alignment.TopCenter),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.56f))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = if (torchEnabled) "TORCH ON" else "SCANNER READY",
                        color = Color.White.copy(alpha = 0.90f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                IconButton(
                    onClick = { torchEnabled = !torchEnabled },
                    enabled = hasCameraPermission,
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.56f)),
                ) {
                    Icon(
                        imageVector = if (torchEnabled) Icons.Rounded.FlashlightOn else Icons.Rounded.FlashlightOff,
                        contentDescription = if (torchEnabled) "Turn off torch" else "Turn on torch",
                        tint = if (torchEnabled) TrustDropColors.AccentSoft else Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            // Permission CTA overlay when camera permission is missing or camera failed to start
            if (!hasCameraPermission || cameraError != null) {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CameraAlt,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = 0.72f),
                        modifier = Modifier.size(32.dp),
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = cameraError ?: "Camera access lets you scan TrustDrop QR codes",
                        color = Color.White.copy(alpha = 0.84f),
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        textAlign = TextAlign.Center,
                    )
                    if (!hasCameraPermission && activity != null) {
                        Spacer(Modifier.height(10.dp))
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(TrustDropColors.Accent)
                                .clickable {
                                    val canAsk = !permissionRequested ||
                                        activity.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)
                                    if (canAsk) {
                                        permissionRequested = true
                                        runCatching { cameraLauncher.launch(Manifest.permission.CAMERA) }
                                    } else {
                                        runCatching {
                                            context.startActivity(
                                                Intent(
                                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                                    Uri.fromParts("package", context.packageName, null),
                                                ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                            )
                                        }
                                    }
                                }
                                .padding(horizontal = 14.dp, vertical = 7.dp),
                        ) {
                            Text(
                                text = "Enable Camera",
                                color = Color.White,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            text = prompt,
            style = MaterialTheme.typography.bodyMedium,
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )

        if (quickSamples.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                quickSamples.forEach { (label, payload) ->
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(TrustDropColors.Accent.copy(alpha = 0.16f))
                            .border(0.8.dp, TrustDropColors.AccentSoft.copy(alpha = 0.35f), CircleShape)
                            .clickable {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                onPayloadDetected(payload)
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QrCodeScanner,
                            contentDescription = null,
                            tint = TrustDropColors.AccentSoft,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(12.dp))
        OutlinedTextField(
            value = manualPayload,
            onValueChange = { manualPayload = it },
            label = { Text("Or enter QR link / invite code") },
            placeholder = { Text(codePlaceholder) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(12.dp))
        PrimaryCapsuleButton(
            label = primaryActionLabel,
            enabled = manualPayload.trim().length >= 4,
            containerColor = TrustDropColors.Accent,
            contentColor = Color.White,
            onClick = { onPayloadDetected(manualPayload.trim()) },
        )
    }
}

@Composable
private fun LiveCameraPreview(
    modifier: Modifier = Modifier,
    onCameraBound: (Camera?) -> Unit,
    onCameraError: (String) -> Unit,
    onQrDecoded: (String) -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val mainExecutor = remember(context) { ContextCompat.getMainExecutor(context) }
    val analyzerExecutor = remember { Executors.newSingleThreadExecutor() }
    val latestOnDecoded by rememberUpdatedState(onQrDecoded)
    val latestOnBound by rememberUpdatedState(onCameraBound)
    val latestOnError by rememberUpdatedState(onCameraError)
    var lastDecodedValue by remember { mutableStateOf<String?>(null) }
    var lastDecodedAtMs by remember { mutableStateOf(0L) }
    var activeCamera by remember { mutableStateOf<Camera?>(null) }

    val previewView = remember(context) {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
        }
    }

    var cameraProviderRef by remember { mutableStateOf<ProcessCameraProvider?>(null) }

    // Keep continuous center auto-focus engaged so TV / monitor QRs stay crisp
    LaunchedEffect(activeCamera, previewView) {
        val cam = activeCamera ?: return@LaunchedEffect
        while (true) {
            runCatching {
                val point = previewView.meteringPointFactory.createPoint(0.5f, 0.5f)
                val action = FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF)
                    .setAutoCancelDuration(2, TimeUnit.SECONDS)
                    .build()
                cam.cameraControl.startFocusAndMetering(action)
            }
            delay(2200L)
        }
    }

    DisposableEffect(lifecycleOwner, previewView) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                runCatching {
                    val provider = future.get()
                    cameraProviderRef = provider
                    val resSelector = ResolutionSelector.Builder()
                        .setResolutionStrategy(
                            ResolutionStrategy(
                                AndroidSize(1280, 720),
                                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER,
                            ),
                        )
                        .build()
                    val preview = Preview.Builder()
                        .setResolutionSelector(resSelector)
                        .build()
                        .also {
                            it.surfaceProvider = previewView.surfaceProvider
                        }
                    val reader = MultiFormatReader().apply {
                        setHints(
                            mapOf(
                                DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE),
                                DecodeHintType.TRY_HARDER to true,
                            ),
                        )
                    }
                    val analysis = ImageAnalysis.Builder()
                        .setResolutionSelector(resSelector)
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                        .also { imageAnalysis ->
                            imageAnalysis.setAnalyzer(analyzerExecutor) { imageProxy ->
                                try {
                                    val decoded = decodeQrFromYPlane(imageProxy, reader)
                                    if (!decoded.isNullOrBlank()) {
                                        val now = System.currentTimeMillis()
                                        if (decoded != lastDecodedValue || (now - lastDecodedAtMs) > 2500L) {
                                            lastDecodedValue = decoded
                                            lastDecodedAtMs = now
                                            Log.d("TrustDropQR", "Decoded QR payload: $decoded")
                                            mainExecutor.execute { latestOnDecoded(decoded) }
                                        }
                                    }
                                } finally {
                                    imageProxy.close()
                                }
                            }
                        }

                    provider.unbindAll()
                    val camera = provider.bindToLifecycle(
                        lifecycleOwner,
                        CameraSelector.DEFAULT_BACK_CAMERA,
                        preview,
                        analysis,
                    )
                    activeCamera = camera
                    latestOnBound(camera)
                }.onFailure { err ->
                    Log.e("TrustDropQR", "CameraX start failed", err)
                    activeCamera = null
                    latestOnBound(null)
                    latestOnError(err.message ?: "Unable to start camera")
                }
            },
            mainExecutor,
        )

        onDispose {
            activeCamera = null
            latestOnBound(null)
            runCatching { cameraProviderRef?.unbindAll() }
            runCatching { analyzerExecutor.shutdown() }
        }
    }

    AndroidView(
        factory = { previewView },
        modifier = modifier,
    )
}

private fun decodeQrFromYPlane(imageProxy: ImageProxy, reader: MultiFormatReader): String? {
    val plane = imageProxy.planes.firstOrNull() ?: return null
    val width = imageProxy.width
    val height = imageProxy.height
    if (width <= 0 || height <= 0) return null

    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    val buffer = plane.buffer
    buffer.rewind()
    val raw = ByteArray(buffer.remaining())
    buffer.get(raw)

    val data = if (pixelStride == 1 && rowStride == width && raw.size >= width * height) {
        raw
    } else {
        val normalized = ByteArray(width * height)
        for (row in 0 until height) {
            val rowStart = row * rowStride
            for (col in 0 until width) {
                val idx = rowStart + col * pixelStride
                if (idx >= raw.size) break
                normalized[row * width + col] = raw[idx]
            }
        }
        normalized
    }

    val source = PlanarYUVLuminanceSource(
        data,
        width,
        height,
        0,
        0,
        width,
        height,
        false,
    )

    // 1. Standard HybridBinarizer
    val hybrid = runCatching {
        reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
    }.also { reader.reset() }.getOrNull()
    if (!hybrid.isNullOrBlank()) return hybrid

    // 2. GlobalHistogramBinarizer (works much better for bright backlit TV screens)
    val global = runCatching {
        reader.decodeWithState(BinaryBitmap(GlobalHistogramBinarizer(source))).text
    }.also { reader.reset() }.getOrNull()
    if (!global.isNullOrBlank()) return global

    // 3. Inverted luminance fallback
    return runCatching {
        reader.decodeWithState(BinaryBitmap(HybridBinarizer(source.invert()))).text
    }.also { reader.reset() }.getOrNull()
}
