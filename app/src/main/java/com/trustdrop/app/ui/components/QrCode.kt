package com.trustdrop.app.ui.components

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
import androidx.compose.material.icons.rounded.FlashlightOff
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.trustdrop.app.ui.theme.TrustDropColors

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
    val matrix = remember(content) { encodeQrMatrix(content) }

    Box(
        modifier = modifier
            .size(size)
            .clip(RoundedCornerShape(20.dp))
            .background(background)
            .padding(quietZone)
            .semantics { contentDescription = "QR Code" },
    ) {
        if (matrix != null && matrix.width > 0) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val modules = matrix.width
                val side = this.size.minDimension
                val cell = side / modules
                val dot = cell * 0.86f
                val radius = CornerRadius(dot * 0.32f, dot * 0.32f)
                val inset = (cell - dot) / 2f
                for (y in 0 until modules) {
                    for (x in 0 until modules) {
                        if (!matrix.get(x, y)) continue
                        drawRoundRect(
                            color = foreground,
                            topLeft = Offset(x * cell + inset, y * cell + inset),
                            size = Size(dot, dot),
                            cornerRadius = radius,
                        )
                    }
                }
            }
        }
    }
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
                EncodeHintType.MARGIN to 0,
                EncodeHintType.CHARACTER_SET to "UTF-8",
            ),
        )
    }.getOrNull()
}

/**
 * Interactive QR scanner viewfinder + payload entry panel for connecting peers and pairing TVs.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QrScannerPanel(
    prompt: String = "Align a TrustDrop peer or Android TV QR code inside the frame",
    codePlaceholder: String = "TD-XXXX-XXX or trustdrop://...",
    primaryActionLabel: String = "Connect QR Payload",
    quickSamples: List<Pair<String, String>> = listOf(
        "Scan Peer (@nova_9120)" to "trustdrop://connect/usr_9120?u=@nova_9120",
        "Scan Living Room TV" to "trustdrop://pair-tv/Living%20Room%20Android%20TV",
    ),
    onPayloadDetected: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var torchEnabled by remember { mutableStateOf(false) }
    var manualPayload by remember { mutableStateOf("") }
    val haptics = LocalHapticFeedback.current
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
                .size(216.dp)
                .bouncyPress {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    val sample = quickSamples.firstOrNull()?.second
                    if (sample != null) onPayloadDetected(sample)
                }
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
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val pad = w * 0.13f
                val corner = w * 0.12f
                val stroke = 3.2.dp.toPx()
                val bracketColor = if (torchEnabled) Color.White else TrustDropColors.AccentSoft

                // Subtle alignment grid lines
                val step = w / 4f
                for (i in 1..3) {
                    val p = step * i
                    drawLine(Color.White.copy(alpha = 0.05f), Offset(p, 0f), Offset(p, h), 1f)
                    drawLine(Color.White.copy(alpha = 0.05f), Offset(0f, p), Offset(w, p), 1f)
                }

                // Four corner reticle brackets
                // Top-left
                drawLine(bracketColor, Offset(pad, pad), Offset(pad + corner, pad), stroke, StrokeCap.Round)
                drawLine(bracketColor, Offset(pad, pad), Offset(pad, pad + corner), stroke, StrokeCap.Round)
                // Top-right
                drawLine(bracketColor, Offset(w - pad - corner, pad), Offset(w - pad, pad), stroke, StrokeCap.Round)
                drawLine(bracketColor, Offset(w - pad, pad), Offset(w - pad, pad + corner), stroke, StrokeCap.Round)
                // Bottom-left
                drawLine(bracketColor, Offset(pad, h - pad - corner), Offset(pad, h - pad), stroke, StrokeCap.Round)
                drawLine(bracketColor, Offset(pad, h - pad), Offset(pad + corner, h - pad), stroke, StrokeCap.Round)
                // Bottom-right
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
                        .background(Color.Black.copy(alpha = 0.48f))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = if (torchEnabled) "TORCH ON" else "SCANNER READY",
                        color = Color.White.copy(alpha = 0.88f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
                IconButton(
                    onClick = { torchEnabled = !torchEnabled },
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.48f)),
                ) {
                    Icon(
                        imageVector = if (torchEnabled) Icons.Rounded.FlashlightOn else Icons.Rounded.FlashlightOff,
                        contentDescription = if (torchEnabled) "Turn off torch" else "Turn on torch",
                        tint = if (torchEnabled) TrustDropColors.AccentSoft else Color.White,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            // Center subtle reticle icon & tap-to-scan hint
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(
                    imageVector = Icons.Rounded.QrCodeScanner,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.42f),
                    modifier = Modifier.size(34.dp),
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Tap frame to test scan",
                    color = Color.White.copy(alpha = 0.72f),
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                )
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
