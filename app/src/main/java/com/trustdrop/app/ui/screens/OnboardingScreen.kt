package com.trustdrop.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trustdrop.app.state.TrustDropStore
import com.trustdrop.app.ui.components.MeshGradientBackground
import com.trustdrop.app.ui.components.PillSegmentedControl
import com.trustdrop.app.ui.components.QrCode
import com.trustdrop.app.ui.components.QrScannerPanel
import com.trustdrop.app.ui.components.TrustDropGlyph
import com.trustdrop.app.ui.components.TrustDropOnboardingPalettes
import com.trustdrop.app.ui.components.cyclingMeshPalette
import com.trustdrop.app.ui.theme.TrustDropColors

/**
 * Bitcord-styled animated mesh onboarding flow for TrustDrop:
 * 1. Welcome & Trusted Sharing Intro
 * 2. Auto-generated / editable @username + permanent User ID
 * 3. Current Device cryptographic registration
 */
@Composable
fun OnboardingScreen(
    initialUsername: String,
    initialDisplayName: String,
    initialDeviceName: String,
    permanentUserId: String,
    onCheckUsername: (String) -> Boolean,
    onGenerateUsername: () -> String,
    onComplete: (username: String, displayName: String, deviceName: String) -> Unit,
    modifier: Modifier = Modifier,
    initialBackendUrl: String = "http://127.0.0.1:3000",
    onBackendUrlChange: (String) -> Unit = {},
    store: TrustDropStore? = null,
) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    var username by rememberSaveable { mutableStateOf(initialUsername) }
    var displayName by rememberSaveable { mutableStateOf(initialDisplayName) }
    var deviceName by rememberSaveable { mutableStateOf(initialDeviceName) }
    var backendUrl by rememberSaveable { mutableStateOf(initialBackendUrl) }
    val focusManager = LocalFocusManager.current

    BackHandler(enabled = page > 0) {
        when (page) {
            4 -> {
                store?.cancelDeviceLinkSession()
                store?.clearRestoreError()
                page = 0
            }
            3 -> store?.finishOnboardingPasskeyStep()
            else -> page -= 1
        }
    }

    val palette = cyclingMeshPalette(TrustDropOnboardingPalettes)

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        MeshGradientBackground(palette = palette)
        Box(
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Black.copy(alpha = 0.08f),
                        0.55f to Color.Transparent,
                        1f to Color.Black.copy(alpha = 0.56f),
                    ),
                ),
        )

        AnimatedContent(
            targetState = page,
            transitionSpec = {
                val forward = targetState > initialState
                val slide = tween<IntOffset>(400)
                (slideInHorizontally(slide) { if (forward) it / 3 else -it / 3 } + fadeIn(tween(300, 80)))
                    .togetherWith(
                        slideOutHorizontally(slide) { if (forward) -it / 3 else it / 3 } + fadeOut(tween(180)),
                    )
            },
            label = "onboardingPage",
            modifier = Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .imePadding(),
        ) { current ->
            val scrollState = rememberScrollState()
            BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .widthIn(max = 520.dp)
                        .heightIn(min = maxHeight)
                        .verticalScroll(scrollState)
                        .padding(horizontal = 26.dp, vertical = 16.dp),
                ) {
                    val welcomeContext = LocalContext.current
                    when (current) {
                        0 -> WelcomeStep(
                            onContinue = {
                                runCatching { focusManager.clearFocus(force = true) }
                                page = 1
                            },
                            onGoogleSignIn = if (store != null) {
                                {
                                    runCatching { focusManager.clearFocus(force = true) }
                                    store.signInWithGoogle(welcomeContext, deviceName = deviceName)
                                }
                            } else null,
                            isGoogleBusy = store?.restoreBusy == true,
                            googleError = store?.restoreError,
                            onRestore = if (store != null) {
                                {
                                    runCatching { focusManager.clearFocus(force = true) }
                                    store.clearRestoreError()
                                    page = 4
                                }
                            } else null,
                        )
                        1 -> IdentityStep(
                            username = username,
                            displayName = displayName,
                            permanentUserId = permanentUserId,
                            isAvailable = onCheckUsername(username),
                            onUsernameChange = { raw ->
                                val cleanHandle = raw.replace("@", "").trimStart().take(23)
                                username = "@$cleanHandle"
                            },
                            onDisplayNameChange = { displayName = it.take(32) },
                            onRegenerate = { username = onGenerateUsername() },
                            onBack = {
                                runCatching { focusManager.clearFocus(force = true) }
                                page = 0
                            },
                            onNext = {
                                runCatching { focusManager.clearFocus(force = true) }
                                page = 2
                            },
                            onRestore = if (store != null) {
                                {
                                    runCatching { focusManager.clearFocus(force = true) }
                                    store.clearRestoreError()
                                    page = 4
                                }
                            } else null,
                        )
                        2 -> DeviceStep(
                            deviceName = deviceName,
                            onDeviceNameChange = { deviceName = it.take(36) },
                            onBack = {
                                runCatching { focusManager.clearFocus(force = true) }
                                page = 1
                            },
                            onFinish = {
                                runCatching { focusManager.clearFocus(force = true) }
                                onBackendUrlChange(backendUrl)
                                onComplete(username, displayName, deviceName)
                                page = 3
                            },
                        )
                        3 -> OnboardingPasskeyStep(
                            store = store,
                            onSkipOrDone = {
                                runCatching { focusManager.clearFocus(force = true) }
                                store?.finishOnboardingPasskeyStep()
                            },
                        )
                        else -> RestoreStep(
                            store = store,
                            initialDeviceName = deviceName,
                            onBack = {
                                runCatching { focusManager.clearFocus(force = true) }
                                store?.cancelDeviceLinkSession()
                                store?.clearRestoreError()
                                page = 0
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.WelcomeStep(
    onContinue: () -> Unit,
    onGoogleSignIn: (() -> Unit)? = null,
    isGoogleBusy: Boolean = false,
    googleError: String? = null,
    onRestore: (() -> Unit)? = null,
) {
    Spacer(Modifier.height(24.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        TrustDropGlyph(size = 38.dp, color = Color.White)
        Spacer(Modifier.width(10.dp))
        Text(
            text = "TrustDrop",
            style = MaterialTheme.typography.headlineMedium,
            color = Color.White,
        )
    }
    Spacer(Modifier.height(22.dp))
    OnboardingTitle("Share files with people you trust.")
    Spacer(Modifier.height(12.dp))
    Text(
        text = "Direct device-to-device transfers across your own phones, Android TV, and trusted contacts — without re-pairing every time.",
        style = MaterialTheme.typography.bodyLarge,
        fontSize = 16.sp,
        lineHeight = 23.sp,
        color = Color.White.copy(alpha = 0.78f),
    )

    Spacer(Modifier.height(22.dp))
    OnboardingFeatureRow(
        icon = Icons.Rounded.VerifiedUser,
        title = "Persistent Identity",
        subtitle = "Unique @username backed by a permanent User ID.",
    )
    Spacer(Modifier.height(14.dp))
    OnboardingFeatureRow(
        icon = Icons.Rounded.Devices,
        title = "Multi-Device & Android TV",
        subtitle = "Each device holds its own cryptographic keypair.",
    )
    Spacer(Modifier.height(14.dp))
    OnboardingFeatureRow(
        icon = Icons.Rounded.Lock,
        title = "Verified P2P Transfers",
        subtitle = "Local LAN first, WebRTC P2P, TURN fallback, SHA-256 check.",
    )

    Spacer(Modifier.weight(1f))
    Spacer(Modifier.height(16.dp))
    if (!googleError.isNullOrBlank()) {
        Text(
            text = googleError,
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFFFCA5A5),
            textAlign = TextAlign.Center,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 10.dp),
        )
    }
    if (onGoogleSignIn != null) {
        OnboardingPillButton(
            label = if (isGoogleBusy) "Signing in with Google…" else "Continue with Google",
            primary = true,
            enabled = !isGoogleBusy,
            onClick = onGoogleSignIn,
        )
        Spacer(Modifier.height(10.dp))
        OnboardingPillButton(
            label = "Create Account",
            primary = false,
            enabled = !isGoogleBusy,
            onClick = onContinue,
        )
    } else {
        OnboardingPillButton(label = "Create Account", primary = true, onClick = onContinue)
    }
    if (onRestore != null) {
        Spacer(Modifier.height(10.dp))
        OnboardingPillButton(
            label = "Restore Existing Account",
            primary = false,
            enabled = !isGoogleBusy,
            onClick = onRestore,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Google · 1-Tap Passkey · Recovery Key / QR · Other Device",
            style = MaterialTheme.typography.bodySmall,
            fontSize = 11.sp,
            color = Color.White.copy(alpha = 0.65f),
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Spacer(Modifier.height(14.dp))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColumnScope.IdentityStep(
    username: String,
    displayName: String,
    permanentUserId: String,
    isAvailable: Boolean,
    onUsernameChange: (String) -> Unit,
    onDisplayNameChange: (String) -> Unit,
    onRegenerate: () -> Unit,
    onBack: () -> Unit,
    onNext: () -> Unit,
    onRestore: (() -> Unit)? = null,
) {
    val keyboardUp = WindowInsets.isImeVisible
    OnboardingBackButton(onBack)
    AnimatedVisibility(
        visible = !keyboardUp,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
    ) {
        Column {
            Spacer(Modifier.height(18.dp))
            OnboardingTitle("Pick your identity.")
        }
    }

    Spacer(Modifier.weight(1f))

    Text(
        text = "DISPLAY NAME",
        style = MaterialTheme.typography.labelMedium,
        color = Color.White.copy(alpha = 0.65f),
        modifier = Modifier.padding(start = 6.dp),
    )
    Spacer(Modifier.height(8.dp))
    OnboardingCapsuleField(
        value = displayName,
        onValueChange = onDisplayNameChange,
        hint = "Your name",
        onDone = onNext,
    )

    Spacer(Modifier.height(18.dp))
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "GENERATED USERNAME",
            style = MaterialTheme.typography.labelMedium,
            color = Color.White.copy(alpha = 0.65f),
            modifier = Modifier.weight(1f),
        )
        Row(
            modifier = Modifier
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.14f))
                .clickable(onClick = onRegenerate)
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Refresh, contentDescription = "Regenerate", tint = Color.White, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(4.dp))
            Text("Randomize", style = MaterialTheme.typography.labelSmall, color = Color.White)
        }
    }
    Spacer(Modifier.height(8.dp))
    OnboardingCapsuleField(
        value = username.removePrefix("@"),
        onValueChange = { handle -> onUsernameChange("@${handle.replace("@", "")}") },
        hint = "swiftfox_4827",
        prefix = "@",
        capitalization = KeyboardCapitalization.None,
        onDone = onNext,
    )
    Spacer(Modifier.height(10.dp))
    Row(
        modifier = Modifier.padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val statusColor = if (isAvailable) TrustDropColors.Online else TrustDropColors.Error
        Box(Modifier.size(8.dp).clip(CircleShape).background(statusColor))
        Spacer(Modifier.width(8.dp))
        Text(
            text = if (isAvailable) {
                if (permanentUserId.isNotBlank()) {
                    "Available · Permanent ID $permanentUserId stays fixed if you rename later."
                } else {
                    "Available · Permanent ID is assigned on registration and stays fixed if you rename later."
                }
            } else {
                "Enter at least 4 characters using letters, numbers, or _."
            },
            style = MaterialTheme.typography.bodyMedium,
            fontSize = 12.sp,
            color = Color.White.copy(alpha = 0.72f),
        )
    }

    Spacer(Modifier.height(24.dp))
    OnboardingPillButton(
        label = "Continue",
        primary = true,
        enabled = isAvailable && displayName.isNotBlank(),
        onClick = onNext,
    )
    if (onRestore != null) {
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(CircleShape)
                .clickable(onClick = onRestore)
                .padding(vertical = 10.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Key, contentDescription = null, tint = Color.White.copy(alpha = 0.85f), modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text(
                text = "Already have an account? Restore Account",
                color = Color.White.copy(alpha = 0.88f),
                fontSize = 13.sp,
                fontWeight = FontWeight.W600,
            )
        }
    }
    Spacer(Modifier.height(12.dp))
}

@Composable
private fun ColumnScope.DeviceStep(
    deviceName: String,
    onDeviceNameChange: (String) -> Unit,
    onBack: () -> Unit,
    onFinish: () -> Unit,
) {
    OnboardingBackButton(onBack)
    Spacer(Modifier.height(18.dp))
    OnboardingTitle("Register this device.")
    Spacer(Modifier.height(12.dp))
    Text(
        text = "Each device generates an independent ED25519 keypair stored in Android Keystore so lost devices can be revoked anytime.",
        style = MaterialTheme.typography.bodyLarge,
        color = Color.White.copy(alpha = 0.76f),
    )

    Spacer(Modifier.weight(1f))

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White.copy(alpha = 0.12f))
            .border(0.5.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(18.dp))
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = TrustDropColors.AccentSoft)
        Spacer(Modifier.width(12.dp))
        Column {
            Text("Android Keystore Ready", style = MaterialTheme.typography.titleMedium, color = Color.White)
            Text(
                "Private key remains hardware-backed on device",
                style = MaterialTheme.typography.bodyMedium,
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.7f),
            )
        }
    }

    Spacer(Modifier.height(16.dp))
    Text(
        text = "DEVICE NAME",
        style = MaterialTheme.typography.labelMedium,
        color = Color.White.copy(alpha = 0.65f),
        modifier = Modifier.padding(start = 6.dp),
    )
    Spacer(Modifier.height(8.dp))
    OnboardingCapsuleField(
        value = deviceName,
        onValueChange = onDeviceNameChange,
        hint = "My Android Phone",
        onDone = onFinish,
    )

    Spacer(Modifier.height(22.dp))
    OnboardingPillButton(
        label = "Continue",
        primary = true,
        enabled = deviceName.isNotBlank(),
        onClick = onFinish,
    )
    Spacer(Modifier.height(12.dp))
}

@Composable
private fun ColumnScope.OnboardingPasskeyStep(
    store: TrustDropStore?,
    onSkipOrDone: () -> Unit,
) {
    val context = LocalContext.current
    val registering = store?.onboardingRegistering == true
    val busy = store?.restoreBusy == true || registering
    val recKey = store?.currentRecoveryKey

    Spacer(Modifier.height(24.dp))
    OnboardingTitle("Add a Passkey.")
    Spacer(Modifier.height(10.dp))
    Text(
        text = "Save a Passkey in Google Password Manager so uninstalling or switching phones restores your @username, contacts, and groups in 1 tap.",
        style = MaterialTheme.typography.bodyLarge,
        color = Color.White.copy(alpha = 0.80f),
    )

    Spacer(Modifier.height(22.dp))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Color.White.copy(alpha = 0.12f))
            .border(0.5.dp, Color.White.copy(alpha = 0.18f), RoundedCornerShape(18.dp))
            .padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Rounded.Key, contentDescription = null, tint = TrustDropColors.AccentSoft)
        Spacer(Modifier.width(12.dp))
        Column {
            Text("1-Tap Uninstall Recovery", style = MaterialTheme.typography.titleMedium, color = Color.White)
            Text(
                text = if (!recKey.isNullOrBlank()) {
                    "Backup Recovery Key also generated (available anytime in Settings → Security)."
                } else {
                    "You can skip now and add a Passkey anytime later inside Settings."
                },
                style = MaterialTheme.typography.bodyMedium,
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.74f),
            )
        }
    }

    if (!store?.restoreError.isNullOrBlank()) {
        Spacer(Modifier.height(12.dp))
        Text(
            text = store?.restoreError.orEmpty(),
            color = Color(0xFFFFB4AB),
            fontSize = 13.sp,
            fontWeight = FontWeight.W600,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF690005).copy(alpha = 0.55f))
                .padding(horizontal = 14.dp, vertical = 10.dp),
        )
    }

    if (registering) {
        Spacer(Modifier.height(10.dp))
        Text(
            text = "Finalizing account registration…",
            color = TrustDropColors.AccentSoft,
            fontSize = 12.sp,
            fontWeight = FontWeight.W600,
        )
    }

    Spacer(Modifier.weight(1f))
    OnboardingPillButton(
        label = if (store?.restoreBusy == true) "Opening Passkey Prompt…" else "Add Passkey",
        primary = true,
        enabled = !busy && (store?.isBackendConnected == true || store == null),
        onClick = {
            if (store == null) {
                onSkipOrDone()
            } else {
                store.registerPasskey(context) {
                    onSkipOrDone()
                }
            }
        },
    )
    Spacer(Modifier.height(10.dp))
    OnboardingPillButton(
        label = "Skip for now",
        primary = false,
        enabled = true,
        onClick = onSkipOrDone,
    )
    Spacer(Modifier.height(14.dp))
}

@Composable
private fun OnboardingTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.displayLarge.copy(
            fontSize = 38.sp,
            lineHeight = 42.sp,
            letterSpacing = (-1.1).sp,
        ),
        color = Color.White,
    )
}

@Composable
private fun OnboardingFeatureRow(icon: ImageVector, title: String, subtitle: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(Color.White.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(title, style = MaterialTheme.typography.titleMedium, color = Color.White)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                fontSize = 13.sp,
                color = Color.White.copy(alpha = 0.68f),
            )
        }
    }
}

@Composable
private fun OnboardingCapsuleField(
    value: String,
    onValueChange: (String) -> Unit,
    hint: String,
    onDone: () -> Unit,
    prefix: String? = null,
    capitalization: KeyboardCapitalization = KeyboardCapitalization.Words,
) {
    val style = MaterialTheme.typography.titleLarge.copy(
        fontSize = 20.sp,
        fontWeight = FontWeight.W700,
        color = Color.White,
    )
    Row(
        Modifier
            .fillMaxWidth()
            .height(58.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.14f))
            .border(0.5.dp, Color.White.copy(alpha = 0.2f), CircleShape)
            .padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!prefix.isNullOrEmpty()) {
            Text(
                text = prefix,
                style = style.copy(color = Color.White.copy(alpha = 0.88f)),
                maxLines = 1,
            )
            Spacer(Modifier.width(2.dp))
        }
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            if (value.isEmpty()) {
                Text(hint, style = style, color = Color.White.copy(alpha = 0.4f), maxLines = 1)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = style,
                cursorBrush = SolidColor(Color.White),
                keyboardOptions = KeyboardOptions(
                    capitalization = capitalization,
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { onDone() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
private fun OnboardingPillButton(
    label: String,
    primary: Boolean,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, spring(stiffness = 900f), label = "onbScale")
    Box(
        Modifier
            .fillMaxWidth()
            .height(56.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.42f
            }
            .clip(CircleShape)
            .background(if (primary) Color.White else Color.White.copy(alpha = 0.16f))
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleMedium,
            fontSize = 17.sp,
            fontWeight = FontWeight.W700,
            color = if (primary) Color.Black else Color.White,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun OnboardingBackButton(onClick: () -> Unit) {
    Box(
        Modifier
            .size(42.dp)
            .clip(CircleShape)
            .background(Color.White.copy(alpha = 0.16f))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
            contentDescription = "Back",
            tint = Color.White,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun ColumnScope.RestoreStep(
    store: TrustDropStore?,
    initialDeviceName: String,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var modeTab by rememberSaveable { mutableIntStateOf(0) } // 0: Recovery Key/QR, 1: Other Device, 2: Passkey
    var handleInput by rememberSaveable { mutableStateOf("") }
    var recoveryKeyInput by rememberSaveable { mutableStateOf("") }
    var deviceNameInput by rememberSaveable { mutableStateOf(initialDeviceName) }
    var showQrScanner by remember { mutableStateOf(false) }

    LaunchedEffect(modeTab) {
        store?.clearRestoreError()
        if (modeTab == 1 && store != null && store.deviceLinkSession == null && !store.restoreBusy) {
            store.startApproveFromOtherDevice(deviceName = deviceNameInput)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            store?.cancelDeviceLinkSession()
        }
    }

    OnboardingBackButton(onBack)
    Spacer(Modifier.height(16.dp))
    OnboardingTitle("Restore account.")
    Spacer(Modifier.height(6.dp))
    Text(
        text = "Recover your @username, trusted contacts, devices, and groups after an uninstall.",
        style = MaterialTheme.typography.bodyMedium,
        color = Color.White.copy(alpha = 0.78f),
    )
    Spacer(Modifier.height(16.dp))

    PillSegmentedControl(
        options = listOf("Recovery", "Device", "Passkey", "Google"),
        selectedIndex = modeTab,
        onSelect = { modeTab = it },
    )
    Spacer(Modifier.height(18.dp))

    if (!store?.restoreError.isNullOrBlank()) {
        Text(
            text = store?.restoreError.orEmpty(),
            color = Color(0xFFFFB4AB),
            fontSize = 13.sp,
            fontWeight = FontWeight.W600,
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color(0xFF690005).copy(alpha = 0.55f))
                .padding(horizontal = 14.dp, vertical = 10.dp),
        )
        Spacer(Modifier.height(12.dp))
    }

    when (modeTab) {
        0 -> {
            Text(
                text = "USERNAME OR INVITE CODE",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.72f),
            )
            Spacer(Modifier.height(8.dp))
            OnboardingCapsuleField(
                value = handleInput,
                onValueChange = { handleInput = it.trimStart().take(36) },
                hint = "@username",
                onDone = {},
                capitalization = KeyboardCapitalization.None,
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = "RECOVERY KEY",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.72f),
            )
            Spacer(Modifier.height(8.dp))
            OnboardingCapsuleField(
                value = recoveryKeyInput,
                onValueChange = { recoveryKeyInput = it.trim().take(120) },
                hint = "TD-REC-XXXX-XXXX-...",
                onDone = {},
                capitalization = KeyboardCapitalization.Characters,
            )
            Spacer(Modifier.height(10.dp))
            if (!showQrScanner) {
                Row(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(Color.White.copy(alpha = 0.14f))
                        .clickable { showQrScanner = true }
                        .padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Scan Recovery QR", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.W600)
                }
            } else {
                QrScannerPanel(
                    onPayloadDetected = { payload ->
                        showQrScanner = false
                        val trimmed = payload.trim()
                        if (trimmed.startsWith("trustdrop://recover?", ignoreCase = true)) {
                            runCatching {
                                val uri = android.net.Uri.parse(trimmed)
                                uri.getQueryParameter("username")?.takeIf { it.isNotBlank() }?.let { handleInput = it }
                                uri.getQueryParameter("key")?.takeIf { it.isNotBlank() }?.let { recoveryKeyInput = it }
                            }.onFailure { recoveryKeyInput = trimmed }
                        } else {
                            recoveryKeyInput = trimmed
                        }
                    },
                )
            }
            Spacer(Modifier.height(14.dp))
            Text(
                text = "THIS DEVICE NAME",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.72f),
            )
            Spacer(Modifier.height(8.dp))
            OnboardingCapsuleField(
                value = deviceNameInput,
                onValueChange = { deviceNameInput = it.take(36) },
                hint = "My Android Phone",
                onDone = {
                    store?.recoverAccountWithKey(handleInput, recoveryKeyInput, deviceNameInput)
                },
            )
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.height(16.dp))
            OnboardingPillButton(
                label = if (store?.restoreBusy == true) "Restoring…" else "Restore Account",
                primary = true,
                enabled = store?.restoreBusy != true && handleInput.isNotBlank() && recoveryKeyInput.length >= 16,
                onClick = {
                    store?.recoverAccountWithKey(handleInput, recoveryKeyInput, deviceNameInput)
                },
            )
        }

        1 -> {
            val linkSession = store?.deviceLinkSession
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(22.dp))
                    .background(Color.White.copy(alpha = 0.12f))
                    .border(0.5.dp, Color.White.copy(alpha = 0.2f), RoundedCornerShape(22.dp))
                    .padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "On your other signed-in phone or TV, open Security → Approve Linked Device (or Scan QR):",
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = 13.sp,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(14.dp))
                if (linkSession != null) {
                    QrCode(content = linkSession.qrPayload, size = 168.dp)
                    Spacer(Modifier.height(12.dp))
                    val formattedCode = if (linkSession.linkCode.length == 6) {
                        "${linkSession.linkCode.take(3)} ${linkSession.linkCode.drop(3)}"
                    } else {
                        linkSession.linkCode
                    }
                    Text(
                        text = formattedCode,
                        color = Color.White,
                        fontSize = 28.sp,
                        fontWeight = FontWeight.W800,
                        letterSpacing = 3.sp,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = store.deviceLinkStatusText ?: "Waiting for approval…",
                        color = Color.White.copy(alpha = 0.72f),
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                    )
                } else {
                    CircularProgressIndicator(color = Color.White, modifier = Modifier.size(32.dp))
                    Spacer(Modifier.height(10.dp))
                    Text("Generating link session…", color = Color.White.copy(alpha = 0.75f), fontSize = 13.sp)
                }
            }
            Spacer(Modifier.height(14.dp))
            OnboardingPillButton(
                label = "Generate New Code",
                primary = false,
                onClick = { store?.startApproveFromOtherDevice(deviceName = deviceNameInput) },
            )
            Spacer(Modifier.weight(1f))
        }

        2 -> {
            Text(
                text = "USERNAME (OPTIONAL FOR DISCOVERABLE PASSKEY)",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.72f),
            )
            Spacer(Modifier.height(8.dp))
            OnboardingCapsuleField(
                value = handleInput,
                onValueChange = { handleInput = it.trimStart().take(36) },
                hint = "@username (leave blank to auto-pick)",
                onDone = {},
                capitalization = KeyboardCapitalization.None,
            )
            Spacer(Modifier.height(14.dp))
            Text(
                text = "THIS DEVICE NAME",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.72f),
            )
            Spacer(Modifier.height(8.dp))
            OnboardingCapsuleField(
                value = deviceNameInput,
                onValueChange = { deviceNameInput = it.take(36) },
                hint = "My Android Phone",
                onDone = {
                    store?.signInWithPasskey(context, handleInput, deviceNameInput)
                },
            )
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.White.copy(alpha = 0.12f))
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Key, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    text = "Uses Android Credential Manager / Google Password Manager Passkey synced to your Google account.",
                    color = Color.White.copy(alpha = 0.82f),
                    fontSize = 13.sp,
                )
            }
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.height(16.dp))
            OnboardingPillButton(
                label = if (store?.restoreBusy == true) "Verifying Passkey…" else "1-Tap Passkey Sign-In",
                primary = true,
                enabled = store?.restoreBusy != true,
                onClick = {
                    store?.signInWithPasskey(context, handleInput, deviceNameInput)
                },
            )
        }

        else -> {
            Text(
                text = "THIS DEVICE NAME",
                style = MaterialTheme.typography.labelMedium,
                color = Color.White.copy(alpha = 0.72f),
            )
            Spacer(Modifier.height(8.dp))
            OnboardingCapsuleField(
                value = deviceNameInput,
                onValueChange = { deviceNameInput = it.take(36) },
                hint = "My Android Phone",
                onDone = {
                    store?.signInWithGoogle(context, deviceName = deviceNameInput)
                },
            )
            Spacer(Modifier.height(16.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Color.White.copy(alpha = 0.12f))
                    .padding(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.AccountCircle, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    text = "All Android phones signed into the same Google account belong to the same TrustDrop identity and restore after uninstall.",
                    color = Color.White.copy(alpha = 0.82f),
                    fontSize = 13.sp,
                )
            }
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.height(16.dp))
            OnboardingPillButton(
                label = if (store?.restoreBusy == true) "Signing in with Google…" else "Continue with Google",
                primary = true,
                enabled = store?.restoreBusy != true,
                onClick = {
                    store?.signInWithGoogle(context, deviceName = deviceNameInput)
                },
            )
        }
    }
    Spacer(Modifier.height(16.dp))
}
