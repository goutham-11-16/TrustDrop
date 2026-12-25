package com.trustdrop.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.BitMatrix
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.trustdrop.app.platform.DesktopFilePicker
import com.trustdrop.app.ui.theme.TrustDropColors
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ImageInfo
import java.io.File
import javax.imageio.ImageIO

/**
 * Bitcord-styled QR code renderer powered by ZXing + Skia for Linux Desktop.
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
    val bytes = ByteArray(w * h * 4)
    for (y in 0 until h) {
        for (x in 0 until w) {
            val argb = if (matrix.get(x, y)) fgArgb else bgArgb
            val idx = (y * w + x) * 4
            // Skia N32 on little-endian x86_64/arm64 is BGRA
            bytes[idx] = (argb and 0xFF).toByte()
            bytes[idx + 1] = ((argb ushr 8) and 0xFF).toByte()
            bytes[idx + 2] = ((argb ushr 16) and 0xFF).toByte()
            bytes[idx + 3] = ((argb ushr 24) and 0xFF).toByte()
        }
    }
    val bmp = Bitmap()
    bmp.allocPixels(ImageInfo.makeN32(w, h, ColorAlphaType.PREMUL))
    bmp.installPixels(bytes)
    return bmp.asComposeImageBitmap()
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

fun decodeQrFromImageFile(file: File): String? = runCatching {
    val img = ImageIO.read(file) ?: return null
    val w = img.width
    val h = img.height
    val pixels = img.getRGB(0, 0, w, h, null, 0, w)
    val source = RGBLuminanceSource(w, h, pixels)
    val bitmap = BinaryBitmap(HybridBinarizer(source))
    val reader = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.TRY_HARDER to true))
    }
    reader.decode(bitmap).text?.takeIf { it.isNotBlank() }
}.getOrNull()

/**
 * Desktop QR pairing / scan panel supporting QR image file decoding and manual/pasted QR payloads.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QrScannerPanel(
    prompt: String = "Paste a TrustDrop peer / TV QR payload or open a QR screenshot image",
    codePlaceholder: String = "TD-XXXX-XXXX or trustdrop://...",
    primaryActionLabel: String = "Connect QR Payload",
    quickSamples: List<Pair<String, String>> = emptyList(),
    onPayloadDetected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var manualCode by remember { mutableStateOf("") }
    var imageError by remember { mutableStateOf<String?>(null) }
    var isPickerOpen by remember { mutableStateOf(false) }
    val uiScope = rememberCoroutineScope()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .frostedGlassCard(RoundedCornerShape(CARD_RADIUS), accentGlow = TrustDropColors.AccentSoft)
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                Icons.Rounded.QrCodeScanner,
                contentDescription = null,
                tint = TrustDropColors.AccentSoft,
                modifier = Modifier.size(22.dp),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    text = "QR / Pair Payload",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.W700,
                )
                Text(
                    text = prompt,
                    style = MaterialTheme.typography.bodyMedium,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        SecondaryCapsuleButton(
            label = "Scan QR from Image File",
            onClick = {
                if (!isPickerOpen) {
                    isPickerOpen = true
                    imageError = null
                    uiScope.launch {
                        try {
                            val picked = withContext(Dispatchers.IO) {
                                DesktopFilePicker.pickSingleFile(title = "Select QR Code Image")
                            }
                            if (picked != null) {
                                val decoded = withContext(Dispatchers.IO) {
                                    decodeQrFromImageFile(picked)
                                }
                                if (decoded != null) {
                                    manualCode = decoded
                                    onPayloadDetected(decoded)
                                } else {
                                    imageError = "No QR code detected in ${picked.name}"
                                }
                            }
                        } finally {
                            isPickerOpen = false
                        }
                    }
                }
            },
        )

        if (imageError != null) {
            Text(
                text = imageError!!,
                fontSize = 12.sp,
                color = TrustDropColors.Error,
            )
        }

        OutlinedTextField(
            value = manualCode,
            onValueChange = { manualCode = it },
            label = { Text(codePlaceholder) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )

        PrimaryCapsuleButton(
            label = primaryActionLabel,
            enabled = manualCode.isNotBlank(),
            onClick = {
                val trimmed = manualCode.trim()
                if (trimmed.isNotEmpty()) {
                    onPayloadDetected(trimmed)
                    manualCode = ""
                }
            },
        )

        if (quickSamples.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                quickSamples.forEach { (label, payload) ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(999.dp))
                            .bouncyPress { onPayloadDetected(payload) }
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                    ) {
                        Text(label, fontSize = 12.sp, fontWeight = FontWeight.W600)
                    }
                }
            }
        }
    }
}
