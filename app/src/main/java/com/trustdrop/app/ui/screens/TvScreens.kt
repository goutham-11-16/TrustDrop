package com.trustdrop.app.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.trustdrop.app.data.ActiveTransfer
import com.trustdrop.app.data.ContactStatus
import com.trustdrop.app.data.FileCategory
import com.trustdrop.app.data.LocalStorageEntry
import com.trustdrop.app.data.PickedFileItem
import com.trustdrop.app.data.TransferDirection
import com.trustdrop.app.data.TransferHistoryItem
import com.trustdrop.app.data.TransferState
import com.trustdrop.app.data.hasAnyStorageReadPermission
import com.trustdrop.app.data.hasRealDocumentPicker
import com.trustdrop.app.data.requiredStorageReadPermissions
import com.trustdrop.app.data.scanLocalStorageEntries
import com.trustdrop.app.state.TrustDropStore
import com.trustdrop.app.ui.components.LocalLiquidGlassEnabled
import com.trustdrop.app.ui.components.LocalReduceBlur
import com.trustdrop.app.ui.components.MeshGradientBackground
import com.trustdrop.app.ui.components.QrCode
import com.trustdrop.app.ui.components.StatusBadgePill
import com.trustdrop.app.ui.components.TrustDropGlyph
import com.trustdrop.app.ui.components.TrustDropOnboardingPalettes
import com.trustdrop.app.ui.components.frostedGlassCard
import com.trustdrop.app.ui.components.liquidGlass
import com.trustdrop.app.ui.theme.TrustDropColors
import kotlinx.coroutines.delay

private val TV_BG_DARK = Color(0xFF070B13)

@Composable
fun TrustDropTvRoot(
    store: TrustDropStore,
    modifier: Modifier = Modifier,
) {
    LaunchedEffect(Unit) {
        store.setDeviceScopedHistory(true)
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                store.onAppResumed()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(store.statusBanner, store.statusBannerIsError) {
        if (store.statusBanner != null) {
            delay(if (store.statusBannerIsError) 4200L else 2800L)
            store.dismissStatusBanner()
        }
    }

    val meshPalette = remember { TrustDropOnboardingPalettes.first() }

    CompositionLocalProvider(
        LocalLiquidGlassEnabled provides store.settings.liquidGlassEnabled,
        LocalReduceBlur provides store.settings.reduceBlur,
    ) {
        Surface(
            modifier = modifier.fillMaxSize(),
            color = TV_BG_DARK,
            contentColor = Color.White,
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Static unblurred radial gradient avoids costly 60fps full-screen blur passes on TV GPUs
                MeshGradientBackground(
                    palette = meshPalette,
                    blurRadius = 0.dp,
                    animate = false,
                )
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    TV_BG_DARK.copy(alpha = 0.56f),
                                    Color(0xFF0B1120).copy(alpha = 0.72f),
                                ),
                            ),
                        )
                        .systemBarsPadding(),
                ) {
                    if (store.showOnboarding) {
                        TvPairingScreen(store = store)
                    } else {
                        TvDashboardScreen(store = store)
                    }

                    store.pendingIncomingRequest?.let { req ->
                        val acceptFocus = remember { FocusRequester() }
                        LaunchedEffect(req.requestId) {
                            runCatching { acceptFocus.requestFocus() }
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.68f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(
                                modifier = Modifier
                                    .width(540.dp)
                                    .liquidGlass(RoundedCornerShape(28.dp), elevation = 24.dp)
                                    .padding(30.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(52.dp)
                                            .clip(RoundedCornerShape(15.dp))
                                            .background(TrustDropColors.Accent.copy(alpha = 0.30f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(Icons.Rounded.Download, contentDescription = null, tint = TrustDropColors.AccentSoft, modifier = Modifier.size(28.dp))
                                    }
                                    Spacer(Modifier.width(14.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text("Incoming File Drop", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.W800, color = Color.White)
                                        Text("From ${req.senderName} (${req.senderDeviceName})", color = Color(0xFFB3C0D9), fontSize = 14.sp)
                                    }
                                }
                                Spacer(Modifier.height(18.dp))
                                Text(req.fileName, fontWeight = FontWeight.W700, fontSize = 20.sp, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Spacer(Modifier.height(4.dp))
                                Text("${req.fileSizeLabel} · ${req.path.label}", color = Color(0xFFA6B6D4), fontSize = 14.sp)
                                Spacer(Modifier.height(26.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.fillMaxWidth()) {
                                    TvActionButton(
                                        label = "Accept File",
                                        icon = Icons.Rounded.CheckCircle,
                                        containerColor = TrustDropColors.Accent,
                                        modifier = Modifier.weight(1f).focusRequester(acceptFocus),
                                        onClick = { store.acceptIncomingTransfer() },
                                    )
                                    TvActionButton(
                                        label = "Decline",
                                        icon = Icons.Rounded.Close,
                                        containerColor = Color(0xFF3A1D24),
                                        contentColor = TrustDropColors.Error,
                                        modifier = Modifier.weight(1f),
                                        onClick = { store.rejectIncomingTransfer() },
                                    )
                                }
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = store.statusBanner != null,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(horizontal = 36.dp, vertical = 24.dp),
                    ) {
                        store.statusBanner?.let { msg ->
                            Row(
                                modifier = Modifier
                                    .liquidGlass(CircleShape, elevation = 16.dp)
                                    .padding(horizontal = 20.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = if (store.statusBannerIsError) Icons.Rounded.ErrorOutline else Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = if (store.statusBannerIsError) TrustDropColors.Error else TrustDropColors.Online,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(msg, color = Color.White, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TvPairingScreen(store: TrustDropStore) {
    var tvName by remember {
        mutableStateOf(
            Build.MODEL?.takeIf { it.isNotBlank() }?.let { "$it TV" } ?: "Living Room Android TV",
        )
    }
    var sharedHousehold by remember { mutableStateOf(true) }
    val primaryBtnFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        if (store.tvPairSession == null && !store.tvPairBusy) {
            store.startTvPairingSession(tvName = tvName, shared = sharedHousehold)
        }
        runCatching { primaryBtnFocus.requestFocus() }
    }

    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 44.dp, vertical = 30.dp),
        horizontalArrangement = Arrangement.spacedBy(32.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .liquidGlass(RoundedCornerShape(16.dp), surfaceTint = TrustDropColors.Accent, elevation = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    TrustDropGlyph(size = 28.dp, color = Color.White)
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("TrustDrop", fontSize = 28.sp, fontWeight = FontWeight.W800, color = Color.White)
                        Spacer(Modifier.width(10.dp))
                        StatusBadgePill("TV Glass Edition", TrustDropColors.AccentSoft)
                    }
                    Text("Instant encrypted file drops straight to your television", color = Color(0xFFC2CEE6), fontSize = 14.sp)
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .frostedGlassCard(RoundedCornerShape(24.dp), accentGlow = TrustDropColors.Accent)
                    .padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("TV Name", fontSize = 13.sp, color = Color(0xFFAEC0DE), fontWeight = FontWeight.W600)
                OutlinedTextField(
                    value = tvName,
                    onValueChange = { tvName = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .tvGlassFocusable(RoundedCornerShape(16.dp)) { sharedHousehold = !sharedHousehold }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Shared Household TV", fontWeight = FontWeight.W700, fontSize = 15.sp, color = Color.White)
                        Text(
                            "Allow family & friends on TrustDrop to scan & drop files to this TV",
                            fontSize = 12.sp,
                            color = Color(0xFFABBBD8),
                        )
                    }
                    Switch(checked = sharedHousehold, onCheckedChange = { sharedHousehold = it })
                }

                TvActionButton(
                    label = if (store.tvPairBusy) "Creating QR…" else "Generate New QR",
                    icon = Icons.Rounded.Refresh,
                    containerColor = TrustDropColors.Accent,
                    modifier = Modifier.fillMaxWidth().focusRequester(primaryBtnFocus),
                    onClick = { store.startTvPairingSession(tvName = tvName, shared = sharedHousehold) },
                )

                Text(
                    text = store.tvPairError ?: store.tvPairStatusMessage ?: "Ready to pair",
                    color = if (store.tvPairError != null) TrustDropColors.Error else TrustDropColors.Online,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.W600,
                )
            }
        }

        Column(
            modifier = Modifier
                .width(384.dp)
                .liquidGlass(RoundedCornerShape(28.dp), elevation = 20.dp)
                .padding(26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Scan from Phone", fontSize = 21.sp, fontWeight = FontWeight.W800, color = Color.White)
            Spacer(Modifier.height(6.dp))
            Text(
                "Profile → Devices → Pair Android TV via QR",
                fontSize = 13.sp,
                color = Color(0xFFC2CEE6),
            )
            Spacer(Modifier.height(18.dp))

            val session = store.tvPairSession
            if (store.tvPairBusy && session == null) {
                Box(modifier = Modifier.size(230.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = TrustDropColors.AccentSoft)
                }
            } else if (session != null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(22.dp))
                        .background(Color.White)
                        .padding(14.dp),
                ) {
                    QrCode(content = session.qrPayload, size = 230.dp)
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    text = "Code: ${session.pairToken}",
                    fontSize = 13.sp,
                    fontWeight = FontWeight.W700,
                    color = TrustDropColors.AccentSoft,
                )
                Text(
                    text = "Waiting for scan… TV connects automatically once claimed",
                    fontSize = 12.sp,
                    color = Color(0xFFB4C3DE),
                )
            } else {
                Box(modifier = Modifier.size(230.dp), contentAlignment = Alignment.Center) {
                    Text(
                        store.tvPairError ?: "Press Generate New QR",
                        color = TrustDropColors.Error,
                        fontSize = 14.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun TvDashboardScreen(store: TrustDropStore) {
    var selectedSection by remember { mutableIntStateOf(0) } // 0=Receive, 1=Send, 2=History, 3=Settings
    var selectedHistoryId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(store.isBackendConnected) {
        if (store.isBackendConnected && store.quickDropSession == null && !store.quickDropBusy) {
            store.generateQuickDropSession()
        }
    }

    BackHandler(enabled = selectedHistoryId != null || selectedSection != 0) {
        if (selectedHistoryId != null) {
            selectedHistoryId = null
        } else if (selectedSection != 0) {
            selectedSection = 0
        }
    }

    val currentDev = store.myDevices.firstOrNull { it.isCurrentDevice } ?: store.myDevices.firstOrNull()

    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp, vertical = 22.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
    ) {
        // Frosted Liquid Glass Navigation Rail
        Column(
            modifier = Modifier
                .width(232.dp)
                .fillMaxHeight()
                .liquidGlass(RoundedCornerShape(28.dp), elevation = 18.dp)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(TrustDropColors.Accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Tv, contentDescription = null, tint = Color.White, modifier = Modifier.size(21.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("TrustDrop TV", fontWeight = FontWeight.W800, fontSize = 16.sp, color = Color.White)
                    Text(
                        currentDev?.name ?: "Android TV",
                        fontSize = 11.sp,
                        color = Color(0xFFAEBEDB),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.height(6.dp))
            TvRailItem(
                label = "Receive & Live",
                icon = Icons.Rounded.QrCode2,
                selected = selectedSection == 0,
                badge = store.activeTransfers.size,
                onClick = { selectedSection = 0; selectedHistoryId = null },
            )
            TvRailItem(
                label = "Send to Device",
                icon = Icons.AutoMirrored.Rounded.Send,
                selected = selectedSection == 1,
                onClick = { selectedSection = 1; selectedHistoryId = null },
            )
            TvRailItem(
                label = "TV History (${store.transferHistory.size})",
                icon = Icons.Rounded.History,
                selected = selectedSection == 2,
                onClick = { selectedSection = 2; selectedHistoryId = null },
            )
            TvRailItem(
                label = "TV Settings",
                icon = Icons.Rounded.Settings,
                selected = selectedSection == 3,
                onClick = { selectedSection = 3; selectedHistoryId = null },
            )

            Spacer(Modifier.weight(1f))
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .frostedGlassCard(RoundedCornerShape(16.dp))
                    .padding(12.dp),
            ) {
                StatusBadgePill(
                    text = if (store.wsConnected) "Live Online" else "Reconnecting…",
                    color = if (store.wsConnected) TrustDropColors.Online else TrustDropColors.Warning,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = store.userProfile.username.ifBlank { "TV Paired" },
                    fontSize = 12.sp,
                    color = Color(0xFFC2CEE6),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Right Main TV Glass Stage
        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text(
                        text = when {
                            selectedHistoryId != null -> "Transfer Details"
                            selectedSection == 0 -> "Ready to Receive Files"
                            selectedSection == 1 -> "Send Files from TV"
                            selectedSection == 2 -> "TV Transfer History"
                            else -> "TV Pairing & Household Sharing"
                        },
                        fontSize = 25.sp,
                        fontWeight = FontWeight.W800,
                        color = Color.White,
                    )
                    Text(
                        text = "${store.activeTransfers.size} active · ${store.transferHistory.size} drops on this TV",
                        fontSize = 13.sp,
                        color = Color(0xFFB5C4DF),
                    )
                }
                TvActionButton(
                    label = if (store.isRefreshing) "Syncing…" else "Refresh",
                    icon = Icons.Rounded.Refresh,
                    containerColor = TrustDropColors.AccentDark,
                    onClick = { store.manualRefresh() },
                )
            }

            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                when {
                    selectedHistoryId != null -> TvHistoryDetailsPane(
                        store = store,
                        transferId = selectedHistoryId!!,
                        onBack = { selectedHistoryId = null },
                    )
                    selectedSection == 0 -> TvReceivePane(store = store)
                    selectedSection == 1 -> TvSendPane(store = store, onSent = { selectedSection = 0 })
                    selectedSection == 2 -> TvHistoryPane(
                        store = store,
                        onOpenDetails = { selectedHistoryId = it },
                    )
                    else -> TvSettingsPane(store = store, currentDeviceId = currentDev?.deviceId)
                }
            }
        }
    }
}

@Composable
private fun TvReceivePane(store: TrustDropStore) {
    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Column(
            modifier = Modifier
                .width(320.dp)
                .fillMaxHeight()
                .frostedGlassCard(RoundedCornerShape(26.dp), accentGlow = TrustDropColors.Accent)
                .padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Bolt, contentDescription = null, tint = TrustDropColors.AccentSoft, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Quick Receive QR", fontWeight = FontWeight.W800, fontSize = 17.sp, color = Color.White)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Any phone can open Quick Transfer → Send & scan to drop files immediately",
                fontSize = 12.sp,
                color = Color(0xFFB3C2DF),
            )
            Spacer(Modifier.height(14.dp))
            val quick = store.quickDropSession
            if (quick != null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color.White)
                        .padding(12.dp),
                ) {
                    QrCode(content = quick.qrPayload, size = 190.dp)
                }
            } else if (!store.quickDropError.isNullOrBlank()) {
                Box(
                    modifier = Modifier.size(190.dp).padding(12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = store.quickDropError.orEmpty(),
                        color = TrustDropColors.Error,
                        fontSize = 12.sp,
                    )
                }
            } else {
                Box(modifier = Modifier.size(190.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = TrustDropColors.AccentSoft)
                }
            }
            Spacer(Modifier.weight(1f))
            TvActionButton(
                label = "Refresh Quick QR",
                icon = Icons.Rounded.Refresh,
                containerColor = TrustDropColors.Accent,
                modifier = Modifier.fillMaxWidth(),
                onClick = { store.generateQuickDropSession(force = true) },
            )
        }

        val pendingTrustRequests = store.contacts.filter { it.status == ContactStatus.PENDING_INCOMING }

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 12.dp),
        ) {
            if (pendingTrustRequests.isNotEmpty()) {
                item {
                    Text("Incoming Trust Requests (${pendingTrustRequests.size})", fontWeight = FontWeight.W700, fontSize = 16.sp, color = TrustDropColors.AccentSoft)
                }
                items(pendingTrustRequests, key = { it.contactId }) { req ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .frostedGlassCard(RoundedCornerShape(20.dp), accentGlow = TrustDropColors.Accent.copy(alpha = 0.25f))
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("${req.displayName} (${req.username})", fontWeight = FontWeight.W700, fontSize = 15.sp, color = Color.White)
                            Text("Wants to share files with this TV", fontSize = 12.sp, color = Color(0xFFAABBD8))
                        }
                        TvActionButton(
                            label = "Accept",
                            icon = Icons.Rounded.CheckCircle,
                            containerColor = TrustDropColors.Accent,
                            onClick = { store.acceptFriendRequest(req.contactId) },
                        )
                        TvActionButton(
                            label = "Decline",
                            icon = Icons.Rounded.Close,
                            containerColor = Color(0xFF3A1D24),
                            contentColor = TrustDropColors.Error,
                            onClick = { store.rejectFriendRequest(req.contactId) },
                        )
                    }
                }
            }
            item {
                Text("Live Transfers", fontWeight = FontWeight.W700, fontSize = 16.sp, color = Color(0xFFD6E0F5))
            }
            if (store.activeTransfers.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .frostedGlassCard(RoundedCornerShape(22.dp))
                            .padding(24.dp),
                    ) {
                        Text("Waiting for incoming files", fontWeight = FontWeight.W700, fontSize = 17.sp, color = Color.White)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Files dropped from your phones, household members, or Quick Transfer QR appear here live and save to ${store.currentSaveLocationDisplay()}.",
                            fontSize = 13.sp,
                            color = Color(0xFFAABBD8),
                        )
                    }
                }
            } else {
                items(store.activeTransfers, key = { it.transferId }) { tx ->
                    TvActiveTransferCard(
                        transfer = tx,
                        onTogglePause = { store.togglePauseTransfer(tx.transferId) },
                        onCancel = { store.cancelTransfer(tx.transferId) },
                    )
                }
            }

            if (store.transferHistory.isNotEmpty()) {
                item {
                    Spacer(Modifier.height(6.dp))
                    Text("Recent Drops on This TV", fontWeight = FontWeight.W700, fontSize = 16.sp, color = Color(0xFFD6E0F5))
                }
                items(store.transferHistory.take(4), key = { it.transferId }) { item ->
                    TvHistoryCard(item = item, onClick = { store.openHistoryFile(item) })
                }
            }
        }
    }
}

@Composable
private fun TvSendPane(
    store: TrustDropStore,
    onSent: () -> Unit,
) {
    val context = LocalContext.current
    var files by remember { mutableStateOf(emptyList<PickedFileItem>()) }
    var showTvStorageBrowser by remember { mutableStateOf(false) }
    var showSendRequestDialog by remember { mutableStateOf(false) }
    var permissionRefreshTick by remember { mutableIntStateOf(0) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            val picked = store.pickFilesFromUris(uris, copyToCache = false)
            if (picked.isNotEmpty()) {
                val existingUris = files.mapNotNull { it.contentUri }.toSet()
                files = picked.filter { it.contentUri !in existingUris } + files
                showTvStorageBrowser = false
            }
        }
    }

    val storagePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { _ ->
        permissionRefreshTick += 1
        showTvStorageBrowser = true
    }

    val openTvPicker: () -> Unit = {
        if (hasAnyStorageReadPermission(context)) {
            showTvStorageBrowser = true
        } else {
            runCatching {
                storagePermissionLauncher.launch(requiredStorageReadPermissions())
            }.onFailure {
                showTvStorageBrowser = true
            }
        }
    }

    val targets = remember(store.myDevices, store.contacts, store.userProfile.username) {
        buildList {
            store.myDevices.filter { !it.isCurrentDevice && !it.isRevoked }.forEach { dev ->
                add(Triple("My Devices", store.userProfile.username, dev))
            }
            store.contacts.filter { it.status == ContactStatus.ACCEPTED }.forEach { contact ->
                contact.devices.filter { !it.isRevoked }.forEach { dev ->
                    add(Triple(contact.effectiveName, contact.username, dev))
                }
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .frostedGlassCard(RoundedCornerShape(20.dp))
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            TvActionButton(
                label = if (files.isEmpty()) "Pick Files from TV Storage" else "Add More Files (${files.size} selected)",
                icon = Icons.Rounded.FolderOpen,
                containerColor = TrustDropColors.Accent,
                onClick = openTvPicker,
            )
            TvActionButton(
                label = "Send Request",
                icon = Icons.Rounded.Verified,
                containerColor = Color(0xFF1F2A3E),
                onClick = { showSendRequestDialog = true },
            )
            if (files.isNotEmpty()) {
                Text(
                    text = files.joinToString { it.name },
                    color = Color(0xFFD6E2F7),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TvActionButton(
                    label = "Clear",
                    icon = Icons.Rounded.Close,
                    containerColor = Color(0xFF3A1D24),
                    contentColor = TrustDropColors.Error,
                    onClick = { files = emptyList() },
                )
            }
        }

        Text("Select Destination Phone or Device", fontWeight = FontWeight.W700, fontSize = 16.sp, color = Color(0xFFD6E0F5))
        if (targets.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .frostedGlassCard(RoundedCornerShape(22.dp))
                    .padding(24.dp),
            ) {
                Text("No destination devices yet", fontWeight = FontWeight.W700, fontSize = 16.sp, color = Color.White)
                Text(
                    "Your phones and trusted contacts appear here once synced.",
                    fontSize = 13.sp,
                    color = Color(0xFFAABBD8),
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(targets) { (ownerLabel, username, dev) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .tvGlassFocusable(RoundedCornerShape(20.dp)) {
                                if (files.isEmpty()) {
                                    store.showError("Pick at least one file first")
                                } else {
                                    store.startSendTransfer(
                                        files = files,
                                        recipientName = ownerLabel,
                                        recipientUsername = username,
                                        deviceName = dev.name,
                                    )
                                    onSent()
                                }
                            }
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Rounded.PhoneAndroid, contentDescription = null, tint = TrustDropColors.AccentSoft, modifier = Modifier.size(24.dp))
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f)) {
                            Text("${dev.name} · $ownerLabel", fontWeight = FontWeight.W700, fontSize = 16.sp, color = Color.White)
                            Text("$username · ${if (dev.isOnline) "Online" else dev.lastSeen}", fontSize = 12.sp, color = if (dev.isOnline) TrustDropColors.Online else Color(0xFFAABBD8))
                        }
                        StatusBadgePill(if (files.isEmpty()) "Pick File First" else "Send ${files.size}", TrustDropColors.AccentSoft)
                    }
                }
            }
        }
    }

    if (showTvStorageBrowser) {
        TvStorageBrowserDialog(
            refreshTick = permissionRefreshTick,
            alreadySelectedUris = files.mapNotNull { it.contentUri }.toSet(),
            hasPermission = hasAnyStorageReadPermission(context),
            onRequestPermission = {
                runCatching {
                    storagePermissionLauncher.launch(requiredStorageReadPermissions())
                }.onFailure {
                    store.showError("Permission prompt unavailable on this TV")
                }
            },
            onLaunchSystemPicker = if (hasRealDocumentPicker(context)) {
                {
                    runCatching {
                        picker.launch(arrayOf("*/*"))
                    }.onFailure {
                        store.showError("No external file picker app found on TV")
                    }
                }
            } else {
                null
            },
            onConfirmSelection = { chosen ->
                val existingUris = files.mapNotNull { it.contentUri }.toSet()
                val added = chosen.map { it.toPickedFileItem() }.filter { it.contentUri !in existingUris }
                if (added.isNotEmpty()) {
                    files = added + files
                }
                showTvStorageBrowser = false
            },
            onDismiss = { showTvStorageBrowser = false },
        )
    }

    if (showSendRequestDialog) {
        TvSendRequestDialog(
            store = store,
            onDismiss = { showSendRequestDialog = false },
        )
    }
}

@Composable
private fun TvSendRequestDialog(
    store: TrustDropStore,
    onDismiss: () -> Unit,
) {
    var peerInput by remember { mutableStateOf("") }
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.58f)
                .frostedGlassCard(RoundedCornerShape(26.dp), accentGlow = TrustDropColors.Accent.copy(alpha = 0.25f))
                .background(Color(0xF50D1422), RoundedCornerShape(26.dp))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Send Trust Request", fontWeight = FontWeight.W800, fontSize = 20.sp, color = Color.White)
            Text(
                text = "Enter a peer's @username or TD-... invite code to connect from this TV.",
                fontSize = 13.sp,
                color = Color(0xFFAABBD8),
            )
            OutlinedTextField(
                value = peerInput,
                onValueChange = { peerInput = it.take(80) },
                singleLine = true,
                label = { Text("@username or TD-XXXX-XXXX-XXXX", color = Color(0xFFA8B9D6), fontSize = 12.sp) },
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    focusedBorderColor = TrustDropColors.AccentSoft,
                    unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
                    cursorColor = TrustDropColors.AccentSoft,
                ),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth(),
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TvActionButton(
                    label = "Cancel",
                    icon = Icons.Rounded.Close,
                    containerColor = Color(0xFF242B3A),
                    modifier = Modifier.weight(1f),
                    onClick = onDismiss,
                )
                TvActionButton(
                    label = "Send Request",
                    icon = Icons.AutoMirrored.Rounded.Send,
                    containerColor = if (peerInput.trim().length >= 3) TrustDropColors.Accent else Color(0xFF283246),
                    modifier = Modifier.weight(1f),
                    onClick = {
                        if (peerInput.trim().length >= 3) {
                            store.handleScannedQrPayload(peerInput.trim())
                            onDismiss()
                        } else {
                            store.showError("Enter a valid @username or invite code")
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun TvStorageBrowserDialog(
    refreshTick: Int,
    alreadySelectedUris: Set<String>,
    hasPermission: Boolean,
    onRequestPermission: () -> Unit,
    onLaunchSystemPicker: (() -> Unit)?,
    onConfirmSelection: (List<LocalStorageEntry>) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    var entries by remember { mutableStateOf<List<LocalStorageEntry>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var activeFilter by remember { mutableStateOf("All") }
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }

    LaunchedEffect(refreshTick, hasPermission) {
        loading = true
        entries = scanLocalStorageEntries(context)
        loading = false
    }

    val filterOptions = listOf("All", "TrustDrop", "Downloads", "Videos", "Photos", "Docs / Other")
    val filteredEntries = remember(entries, activeFilter) {
        when (activeFilter) {
            "TrustDrop" -> entries.filter { it.sourceLabel == "TrustDrop" }
            "Downloads" -> entries.filter { it.sourceLabel == "Downloads" || it.sourceLabel == "TrustDrop" }
            "Videos" -> entries.filter { it.category == FileCategory.VIDEO }
            "Photos" -> entries.filter { it.category == FileCategory.IMAGE }
            "Docs / Other" -> entries.filter { it.category == FileCategory.DOCUMENT || it.category == FileCategory.ARCHIVE }
            else -> entries
        }
    }
    val selectedEntries = remember(entries, selectedIds) {
        entries.filter { it.id in selectedIds }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth(0.9f)
                .fillMaxHeight(0.86f)
                .frostedGlassCard(RoundedCornerShape(28.dp), accentGlow = TrustDropColors.Accent.copy(alpha = 0.2f))
                .background(Color(0xF20D1422), RoundedCornerShape(28.dp))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = TrustDropColors.AccentSoft, modifier = Modifier.size(26.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = "TV Storage Browser",
                        fontWeight = FontWeight.W800,
                        fontSize = 20.sp,
                        color = Color.White,
                    )
                    Text(
                        text = if (loading) {
                            "Scanning TV internal storage & USB drives…"
                        } else {
                            "${filteredEntries.size} files shown · Use D-pad OK to select multiple files"
                        },
                        fontSize = 12.sp,
                        color = Color(0xFFAABBD8),
                    )
                }
                if (!hasPermission) {
                    TvActionButton(
                        label = "Allow Storage",
                        icon = Icons.Rounded.FolderOpen,
                        containerColor = TrustDropColors.Accent,
                        onClick = onRequestPermission,
                    )
                }
                if (onLaunchSystemPicker != null) {
                    TvActionButton(
                        label = "System Picker",
                        icon = Icons.AutoMirrored.Rounded.OpenInNew,
                        containerColor = Color(0xFF1D293D),
                        onClick = onLaunchSystemPicker,
                    )
                }
                TvActionButton(
                    label = "Close",
                    icon = Icons.Rounded.Close,
                    containerColor = Color(0xFF283246),
                    onClick = onDismiss,
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                filterOptions.forEach { option ->
                    val selected = activeFilter == option
                    TvActionButton(
                        label = option,
                        icon = when (option) {
                            "Videos" -> Icons.Rounded.Movie
                            "Photos" -> Icons.Rounded.Image
                            "Docs / Other" -> Icons.Rounded.Description
                            "TrustDrop", "Downloads" -> Icons.Rounded.Download
                            else -> Icons.Rounded.FolderOpen
                        },
                        containerColor = if (selected) TrustDropColors.Accent else Color(0xFF192234),
                        onClick = { activeFilter = option },
                    )
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
            ) {
                when {
                    loading -> {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                CircularProgressIndicator(color = TrustDropColors.AccentSoft)
                                Text("Scanning TV folders…", color = Color(0xFFC2CEE6), fontSize = 14.sp)
                            }
                        }
                    }

                    filteredEntries.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .frostedGlassCard(RoundedCornerShape(20.dp))
                                .padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = if (!hasPermission) {
                                        "Storage access needed to list TV media & downloads"
                                    } else {
                                        "No files found in $activeFilter"
                                    },
                                    fontWeight = FontWeight.W700,
                                    fontSize = 16.sp,
                                    color = Color.White,
                                )
                                Text(
                                    text = "Files saved in Download/TrustDrop, Downloads, Movies, Pictures, or connected USB drives appear here.",
                                    fontSize = 13.sp,
                                    color = Color(0xFFAABBD8),
                                )
                                if (!hasPermission) {
                                    Spacer(Modifier.height(6.dp))
                                    TvActionButton(
                                        label = "Grant Storage Permission",
                                        icon = Icons.Rounded.FolderOpen,
                                        containerColor = TrustDropColors.Accent,
                                        onClick = onRequestPermission,
                                    )
                                }
                            }
                        }
                    }

                    else -> {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(filteredEntries, key = { it.id }) { entry ->
                                val isChecked = entry.id in selectedIds
                                val alreadyAdded = entry.contentUri in alreadySelectedUris
                                val icon = when (entry.category) {
                                    FileCategory.IMAGE -> Icons.Rounded.Image
                                    FileCategory.VIDEO -> Icons.Rounded.Movie
                                    FileCategory.DOCUMENT -> Icons.Rounded.Description
                                    else -> if (entry.mimeLabel in setOf("MP3", "M4A", "WAV", "FLAC", "AAC")) {
                                        Icons.Rounded.MusicNote
                                    } else {
                                        Icons.AutoMirrored.Rounded.InsertDriveFile
                                    }
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .tvGlassFocusable(
                                            shape = RoundedCornerShape(18.dp),
                                            accentGlow = if (isChecked) TrustDropColors.Accent.copy(alpha = 0.25f) else null,
                                        ) {
                                            selectedIds = if (isChecked) {
                                                selectedIds - entry.id
                                            } else {
                                                selectedIds + entry.id
                                            }
                                        }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Icon(
                                        imageVector = if (isChecked) Icons.Rounded.CheckBox else Icons.Rounded.CheckBoxOutlineBlank,
                                        contentDescription = null,
                                        tint = if (isChecked) TrustDropColors.Online else Color(0xFF9FB2D3),
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Icon(
                                        imageVector = icon,
                                        contentDescription = null,
                                        tint = TrustDropColors.AccentSoft,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = entry.name,
                                            fontWeight = FontWeight.W700,
                                            fontSize = 15.sp,
                                            color = Color.White,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${entry.sourceLabel} · ${entry.sizeLabel} · ${entry.mimeLabel}" +
                                                if (alreadyAdded) " · Already staged" else "",
                                            fontSize = 12.sp,
                                            color = Color(0xFFAABBD8),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = if (selectedEntries.isEmpty()) {
                        "Select one or more files to send"
                    } else {
                        "${selectedEntries.size} file(s) selected"
                    },
                    color = Color(0xFFD6E2F7),
                    fontSize = 14.sp,
                    fontWeight = FontWeight.W600,
                    modifier = Modifier.weight(1f),
                )
                if (selectedEntries.isNotEmpty()) {
                    TvActionButton(
                        label = "Clear",
                        icon = Icons.Rounded.Close,
                        containerColor = Color(0xFF283246),
                        onClick = { selectedIds = emptySet() },
                    )
                }
                TvActionButton(
                    label = "Cancel",
                    icon = Icons.Rounded.Close,
                    containerColor = Color(0xFF242B3A),
                    onClick = onDismiss,
                )
                if (selectedEntries.isNotEmpty()) {
                    TvActionButton(
                        label = "Use Selected (${selectedEntries.size})",
                        icon = Icons.Rounded.CheckCircle,
                        containerColor = TrustDropColors.Accent,
                        onClick = { onConfirmSelection(selectedEntries) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TvHistoryPane(
    store: TrustDropStore,
    onOpenDetails: (String) -> Unit,
) {
    if (store.transferHistory.isEmpty()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .frostedGlassCard(RoundedCornerShape(22.dp))
                .padding(26.dp),
        ) {
            Text("No transfers on this TV yet", fontWeight = FontWeight.W700, fontSize = 18.sp, color = Color.White)
            Spacer(Modifier.height(6.dp))
            Text(
                "Only files sent to or from this TV appear here (other devices' private transfers stay hidden).",
                fontSize = 13.sp,
                color = Color(0xFFAABBD8),
            )
        }
        return
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(store.transferHistory, key = { it.transferId }) { item ->
            TvHistoryCard(item = item, onClick = { onOpenDetails(item.transferId) })
        }
    }
}

@Composable
private fun TvHistoryDetailsPane(
    store: TrustDropStore,
    transferId: String,
    onBack: () -> Unit,
) {
    val item = store.transferHistory.firstOrNull { it.transferId == transferId }
    if (item == null) {
        TvActionButton(label = "Back to History", icon = Icons.Rounded.Close, containerColor = Color.White.copy(alpha = 0.14f), onClick = onBack)
        return
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .frostedGlassCard(RoundedCornerShape(26.dp), accentGlow = TrustDropColors.Accent)
            .padding(26.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(item.fileName, fontWeight = FontWeight.W800, fontSize = 22.sp, color = Color.White)
        Text("From/To: ${item.peerName} (${item.deviceName})", color = Color(0xFFC2CEE6), fontSize = 14.sp)
        Text("Size: ${item.fileSizeLabel} · Path: ${item.path.label} · Status: ${item.state.label}", color = Color(0xFFC2CEE6), fontSize = 14.sp)
        Text("Integrity: ${if (item.sha256Verified) "SHA-256 Verified" else "Unverified"} · Recorded: ${item.timestamp}", color = TrustDropColors.TransferSuccess, fontSize = 14.sp)
        Text("Transfer ID: ${item.transferId}", color = Color(0xFF9FB0CE), fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            if (item.state == TransferState.COMPLETED) {
                TvActionButton(
                    label = "Open File on TV",
                    icon = Icons.AutoMirrored.Rounded.OpenInNew,
                    containerColor = TrustDropColors.Accent,
                    onClick = { store.openHistoryFile(item) },
                )
            }
            TvActionButton(
                label = "Back to History",
                icon = Icons.Rounded.History,
                containerColor = Color.White.copy(alpha = 0.14f),
                onClick = onBack,
            )
        }
    }
}

@Composable
private fun TvSettingsPane(
    store: TrustDropStore,
    currentDeviceId: String?,
) {
    LaunchedEffect(currentDeviceId) {
        if (!currentDeviceId.isNullOrBlank()) {
            store.loadSharedDeviceMembers(currentDeviceId)
            if (store.activeShareQrPayload == null) {
                store.createShareTvQr(currentDeviceId)
            }
        }
    }

    val ctx = LocalContext.current
    var confirmUnpair by remember { mutableStateOf(false) }
    var customPathInput by remember(store.settings.saveRelativePath) {
        mutableStateOf(store.settings.saveRelativePath)
    }

    val folderPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { treeUri ->
        if (treeUri != null) {
            val seg = treeUri.lastPathSegment?.substringAfterLast(':')?.ifBlank { null } ?: "Selected Folder"
            store.updateSaveTreeUri(treeUri, seg)
        }
    }

    val hasTreePicker = remember(ctx) {
        runCatching {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
            intent.resolveActivity(ctx.packageManager) != null
        }.getOrDefault(false)
    }

    val presets = remember {
        listOf(
            "Download/TrustDrop" to "TrustDrop",
            "Download" to "Downloads",
            "Download/Movies" to "Movies",
            "Documents/TrustDrop" to "Documents",
        )
    }

    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .frostedGlassCard(RoundedCornerShape(26.dp))
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text("Device & Account", fontWeight = FontWeight.W800, fontSize = 18.sp, color = Color.White)
            Text("Owner: ${store.userProfile.displayName} (${store.userProfile.username})", color = Color(0xFFC2CEE6), fontSize = 14.sp)
            Text("Invite Code: ${store.userProfile.inviteCode.ifBlank { "—" }} · Devices: ${store.myDevices.count { !it.isRevoked }}", color = Color(0xFFC2CEE6), fontSize = 13.sp)

            val sharedMembers = if (!currentDeviceId.isNullOrBlank()) store.sharedMembersByDevice[currentDeviceId].orEmpty() else emptyList()
            if (sharedMembers.isNotEmpty()) {
                Text("Household Members (${sharedMembers.size})", fontWeight = FontWeight.W700, fontSize = 13.sp, color = TrustDropColors.AccentSoft)
                sharedMembers.take(3).forEach { m ->
                    Text("• ${m.displayName} (${m.username}) · ${m.role}", color = Color(0xFFD6E0F5), fontSize = 12.sp)
                }
            }

            Spacer(Modifier.height(4.dp))
            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.12f)))
            Spacer(Modifier.height(2.dp))

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Rounded.FolderOpen, contentDescription = null, tint = TrustDropColors.AccentSoft, modifier = Modifier.size(18.dp))
                Text("Save Files To", fontWeight = FontWeight.W800, fontSize = 17.sp, color = Color.White)
            }
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = Color.White.copy(alpha = 0.08f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)) {
                    Text("Active Path", fontSize = 11.sp, color = Color(0xFFA2B4D4))
                    Text(
                        text = store.currentSaveLocationDisplay(),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.W700,
                        color = TrustDropColors.AccentSoft,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                presets.take(2).forEach { (rel, label) ->
                    val selected = store.settings.saveTreeUri == null &&
                        store.sanitizeRelativeSavePath(store.settings.saveRelativePath).equals(rel, ignoreCase = true)
                    TvActionButton(
                        label = label,
                        icon = if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.FolderOpen,
                        containerColor = if (selected) TrustDropColors.Accent else Color.White.copy(alpha = 0.11f),
                        modifier = Modifier.weight(1f),
                        onClick = { store.updateSaveRelativePath(rel) },
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                presets.drop(2).forEach { (rel, label) ->
                    val selected = store.settings.saveTreeUri == null &&
                        store.sanitizeRelativeSavePath(store.settings.saveRelativePath).equals(rel, ignoreCase = true)
                    TvActionButton(
                        label = label,
                        icon = if (selected) Icons.Rounded.CheckCircle else Icons.Rounded.FolderOpen,
                        containerColor = if (selected) TrustDropColors.Accent else Color.White.copy(alpha = 0.11f),
                        modifier = Modifier.weight(1f),
                        onClick = { store.updateSaveRelativePath(rel) },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = customPathInput,
                    onValueChange = { customPathInput = it },
                    singleLine = true,
                    label = { Text("Custom Folder (e.g. Download/TV)", color = Color(0xFFA8B9D6), fontSize = 12.sp) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = TrustDropColors.AccentSoft,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
                        cursorColor = TrustDropColors.AccentSoft,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f),
                )
                TvActionButton(
                    label = "Set Path",
                    icon = Icons.Rounded.CheckCircle,
                    containerColor = TrustDropColors.Accent,
                    onClick = { store.updateSaveRelativePath(customPathInput) },
                )
                if (hasTreePicker) {
                    TvActionButton(
                        label = "Browse",
                        icon = Icons.Rounded.FolderOpen,
                        containerColor = Color.White.copy(alpha = 0.14f),
                        onClick = {
                            runCatching { folderPicker.launch(null) }.onFailure {
                                store.showMessage("TV firmware does not support folder picker — use presets or Set Path")
                            }
                        },
                    )
                }
            }

            Spacer(Modifier.height(4.dp))
            Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.12f)))
            Spacer(Modifier.height(2.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("FCM High-Priority Push", fontWeight = FontWeight.W700, fontSize = 15.sp, color = Color.White)
                    Text(
                        text = when {
                            store.fcmPushActiveOnServer -> "Active — instant wake via Google Firebase Push"
                            store.settings.fcmPushEnabled && com.trustdrop.app.state.TrustDropAppHolder.hasConfiguredFirebaseApp(ctx) ->
                                "Default ON — Firebase linked (add server Admin key for closed-app push)"
                            store.settings.fcmPushEnabled ->
                                "Default ON — needs Firebase google-services.json to wake when closed"
                            else -> "Paused — enable to wake TV via push"
                        },
                        color = Color(0xFFA2B4D4),
                        fontSize = 12.sp,
                    )
                }
                Switch(
                    checked = store.settings.fcmPushEnabled,
                    onCheckedChange = { store.setFcmPushEnabled(it) },
                )
            }

            Spacer(Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Always Ready in Background", fontWeight = FontWeight.W700, fontSize = 15.sp, color = Color.White)
                    Text(
                        text = if (store.settings.alwaysReadyEnabled) "Active — optional fallback listener for non-GMS TVs" else "Optional fallback for TVs without Play Services",
                        color = Color(0xFFA2B4D4),
                        fontSize = 12.sp,
                    )
                }
                Switch(
                    checked = store.settings.alwaysReadyEnabled,
                    onCheckedChange = { store.setAlwaysReadyBackground(it) },
                )
            }

            var tvLinkCode by remember { mutableStateOf("") }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedTextField(
                    value = tvLinkCode,
                    onValueChange = { tvLinkCode = it.filter { c -> c.isDigit() }.take(6) },
                    singleLine = true,
                    label = { Text("Approve Reinstalled Phone (6-Digit Code)", color = Color(0xFFA8B9D6), fontSize = 12.sp) },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                        focusedBorderColor = TrustDropColors.AccentSoft,
                        unfocusedBorderColor = Color.White.copy(alpha = 0.25f),
                        cursorColor = TrustDropColors.AccentSoft,
                    ),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.weight(1f),
                )
                TvActionButton(
                    label = "Approve",
                    icon = Icons.Rounded.CheckCircle,
                    containerColor = if (tvLinkCode.length == 6) TrustDropColors.Accent else Color.White.copy(alpha = 0.12f),
                    onClick = {
                        if (tvLinkCode.length == 6) {
                            store.approveOtherDevice(tvLinkCode) { tvLinkCode = "" }
                        }
                    },
                )
            }

            Spacer(Modifier.height(6.dp))
            if (!confirmUnpair) {
                TvActionButton(
                    label = "Unpair / Reset This TV",
                    icon = Icons.Rounded.Close,
                    containerColor = Color(0xFF3A1D24),
                    contentColor = TrustDropColors.Error,
                    onClick = { confirmUnpair = true },
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionButton(
                        label = "Confirm Unpair TV",
                        icon = Icons.Rounded.Close,
                        containerColor = TrustDropColors.Error,
                        onClick = { store.signOutToOnboarding() },
                    )
                    TvActionButton(
                        label = "Cancel",
                        icon = Icons.Rounded.CheckCircle,
                        containerColor = Color.White.copy(alpha = 0.14f),
                        onClick = { confirmUnpair = false },
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .width(326.dp)
                .liquidGlass(RoundedCornerShape(26.dp), elevation = 16.dp)
                .padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Share, contentDescription = null, tint = TrustDropColors.AccentSoft, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Share TV Access QR", fontWeight = FontWeight.W800, fontSize = 16.sp, color = Color.White)
            }
            Text(
                "Other family phones can scan this from Scan QR to add this TV to their My Devices",
                fontSize = 12.sp,
                color = Color(0xFFB3C2DF),
            )
            val shareQr = store.activeShareQrPayload
            if (shareQr != null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color.White)
                        .padding(10.dp),
                ) {
                    QrCode(content = shareQr, size = 180.dp)
                }
            } else {
                Box(modifier = Modifier.size(180.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = TrustDropColors.AccentSoft)
                }
            }
            if (!currentDeviceId.isNullOrBlank()) {
                TvActionButton(
                    label = "New Share QR",
                    icon = Icons.Rounded.Refresh,
                    containerColor = Color.White.copy(alpha = 0.14f),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { store.createShareTvQr(currentDeviceId) },
                )
            }
        }
    }
}

@Composable
private fun TvActiveTransferCard(
    transfer: ActiveTransfer,
    onTogglePause: () -> Unit,
    onCancel: () -> Unit,
) {
    val pct = (transfer.progress * 100).toInt()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .frostedGlassCard(RoundedCornerShape(22.dp), accentGlow = TrustDropColors.Accent)
            .padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                imageVector = if (transfer.direction == TransferDirection.SENDING) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                contentDescription = null,
                tint = TrustDropColors.AccentSoft,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(transfer.fileName, fontWeight = FontWeight.W700, fontSize = 16.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${transfer.peerName} (${transfer.deviceName}) · $pct% · ${transfer.speedLabel} · ETA ${transfer.etaLabel}", fontSize = 12.sp, color = Color(0xFFB5C4DF))
            }
        }
        Spacer(Modifier.height(10.dp))
        LinearProgressIndicator(
            progress = { transfer.progress },
            modifier = Modifier.fillMaxWidth().height(7.dp).clip(CircleShape),
            color = TrustDropColors.Accent,
            trackColor = Color.White.copy(alpha = 0.14f),
        )
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvActionButton(
                label = if (transfer.state == TransferState.PAUSED) "Resume" else "Pause",
                icon = if (transfer.state == TransferState.PAUSED) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                containerColor = Color.White.copy(alpha = 0.14f),
                onClick = onTogglePause,
            )
            TvActionButton(
                label = "Cancel",
                icon = Icons.Rounded.Close,
                containerColor = Color(0xFF3A1D24),
                contentColor = TrustDropColors.Error,
                onClick = onCancel,
            )
        }
    }
}

@Composable
private fun TvHistoryCard(
    item: TransferHistoryItem,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .tvGlassFocusable(RoundedCornerShape(20.dp), onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = if (item.direction == TransferDirection.SENDING) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
            contentDescription = null,
            tint = if (item.state == TransferState.COMPLETED) TrustDropColors.TransferSuccess else TrustDropColors.Error,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.fileName, fontWeight = FontWeight.W700, fontSize = 15.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("${item.peerName} (${item.deviceName}) · ${item.fileSizeLabel} · ${item.path.label}", fontSize = 12.sp, color = Color(0xFFB5C4DF), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (item.sha256Verified) {
            Icon(Icons.Rounded.Verified, contentDescription = null, tint = TrustDropColors.TransferSuccess, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(item.timestamp, fontSize = 12.sp, color = Color(0xFF9EB0CF))
    }
}

@Composable
private fun TvRailItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    badge: Int = 0,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.03f else 1f, tween(140), label = "railScale")
    val borderColor by animateColorAsState(
        when {
            focused -> Color.White
            selected -> TrustDropColors.AccentSoft.copy(alpha = 0.55f)
            else -> Color.White.copy(alpha = 0.08f)
        },
        tween(140),
        label = "railBorder",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(16.dp))
            .background(
                when {
                    selected -> TrustDropColors.Accent.copy(alpha = 0.86f)
                    focused -> Color.White.copy(alpha = 0.14f)
                    else -> Color.White.copy(alpha = 0.04f)
                },
            )
            .border(if (focused) 2.dp else 0.8.dp, borderColor, RoundedCornerShape(16.dp))
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .focusable()
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = if (selected || focused) Color.White else Color(0xFFA8B9D6), modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.W700 else FontWeight.W500,
            color = if (selected || focused) Color.White else Color(0xFFD6E0F5),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (badge > 0) {
            StatusBadgePill(badge.toString(), if (selected) Color.White else TrustDropColors.AccentSoft)
        }
    }
}

@Composable
private fun TvActionButton(
    label: String,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color = Color.White,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.04f else 1f, tween(140), label = "tvBtnScale")
    val borderColor by animateColorAsState(
        if (focused) Color.White else Color.White.copy(alpha = 0.18f),
        tween(140),
        label = "tvBtnBorder",
    )
    Row(
        modifier = modifier
            .height(46.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .liquidGlass(CircleShape, surfaceTint = containerColor, elevation = if (focused) 16.dp else 6.dp)
            .border(if (focused) 2.2.dp else 0.6.dp, borderColor, CircleShape)
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            )
            .focusable()
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.W700, color = contentColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Modifier.tvGlassFocusable(
    shape: CornerBasedShape = RoundedCornerShape(18.dp),
    accentGlow: Color? = null,
    onClick: () -> Unit,
): Modifier {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.025f else 1f, tween(140), label = "tvGlassScale")
    val borderColor by animateColorAsState(
        if (focused) Color.White else Color.White.copy(alpha = 0.14f),
        tween(140),
        label = "tvGlassBorder",
    )
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .frostedGlassCard(shape = shape, accentGlow = if (focused) TrustDropColors.Accent else accentGlow)
        .border(if (focused) 2.2.dp else 0.8.dp, borderColor, shape)
        .onFocusChanged { focused = it.isFocused }
        .clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = onClick,
        )
        .focusable()
}
