package com.trustdrop.app.ui.screens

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
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.trustdrop.app.data.ActiveTransfer
import com.trustdrop.app.data.ContactStatus
import com.trustdrop.app.data.PickedFileItem
import com.trustdrop.app.data.TransferDirection
import com.trustdrop.app.data.TransferHistoryItem
import com.trustdrop.app.data.TransferState
import com.trustdrop.app.state.TrustDropStore
import com.trustdrop.app.ui.components.QrCode
import com.trustdrop.app.ui.components.StatusBadgePill
import com.trustdrop.app.ui.components.TrustDropGlyph
import com.trustdrop.app.ui.theme.TrustDropColors
import kotlinx.coroutines.delay

private val TV_BG_TOP = Color(0xFF0A0F1A)
private val TV_BG_BOTTOM = Color(0xFF0E1525)
private val TV_CARD_BG = Color(0xFF151D2F)
private val TV_RAIL_BG = Color(0xFF111828)

@Composable
fun TrustDropTvRoot(
    store: TrustDropStore,
    modifier: Modifier = Modifier,
) {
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

    Surface(
        modifier = modifier.fillMaxSize(),
        color = TV_BG_TOP,
        contentColor = Color.White,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Brush.verticalGradient(listOf(TV_BG_TOP, TV_BG_BOTTOM)))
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
                        .background(Color.Black.copy(alpha = 0.72f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        modifier = Modifier
                            .width(520.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .background(TV_CARD_BG)
                            .border(1.5.dp, TrustDropColors.AccentSoft.copy(alpha = 0.65f), RoundedCornerShape(24.dp))
                            .padding(28.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(TrustDropColors.Accent.copy(alpha = 0.25f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.Download, contentDescription = null, tint = TrustDropColors.AccentSoft, modifier = Modifier.size(26.dp))
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Incoming File", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.W700, color = Color.White)
                                Text("From ${req.senderName} (${req.senderDeviceName})", color = Color(0xFFB3C0D9), fontSize = 14.sp)
                            }
                        }
                        Spacer(Modifier.height(18.dp))
                        Text(req.fileName, fontWeight = FontWeight.W700, fontSize = 19.sp, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(4.dp))
                        Text("${req.fileSizeLabel} · ${req.path.label}", color = Color(0xFF9FB0CE), fontSize = 14.sp)
                        Spacer(Modifier.height(24.dp))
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
                                containerColor = Color(0xFF2B222A),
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
                            .clip(CircleShape)
                            .background(TV_CARD_BG)
                            .border(1.dp, if (store.statusBannerIsError) TrustDropColors.Error else TrustDropColors.AccentSoft, CircleShape)
                            .padding(horizontal = 18.dp, vertical = 12.dp),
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
            .padding(horizontal = 44.dp, vertical = 32.dp),
        horizontalArrangement = Arrangement.spacedBy(36.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(TrustDropColors.Accent.copy(alpha = 0.25f)),
                    contentAlignment = Alignment.Center,
                ) {
                    TrustDropGlyph(size = 28.dp, color = Color.White)
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("TrustDrop", fontSize = 26.sp, fontWeight = FontWeight.W800, color = Color.White)
                        Spacer(Modifier.width(10.dp))
                        StatusBadgePill("TV Edition", TrustDropColors.AccentSoft)
                    }
                    Text("Instant trusted file drops to your television", color = Color(0xFFA8B5CE), fontSize = 14.sp)
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(TV_CARD_BG)
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("TV Name", fontSize = 13.sp, color = Color(0xFF98A7C3), fontWeight = FontWeight.W600)
                OutlinedTextField(
                    value = tvName,
                    onValueChange = { tvName = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFF1C263B))
                        .tvFocusable(onClick = { sharedHousehold = !sharedHousehold })
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Shared Household TV", fontWeight = FontWeight.W700, fontSize = 14.sp, color = Color.White)
                        Text(
                            "Allow other household TrustDrop users to scan & drop to this TV",
                            fontSize = 12.sp,
                            color = Color(0xFF98A7C3),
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
                .width(380.dp)
                .clip(RoundedCornerShape(26.dp))
                .background(TV_CARD_BG)
                .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(26.dp))
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text("Scan from Phone", fontSize = 20.sp, fontWeight = FontWeight.W700, color = Color.White)
            Spacer(Modifier.height(6.dp))
            Text(
                "Profile → Devices → Pair Android TV via QR",
                fontSize = 13.sp,
                color = Color(0xFFA8B5CE),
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
                        .clip(RoundedCornerShape(20.dp))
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
                    color = Color(0xFF98A7C3),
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

    LaunchedEffect(Unit) {
        if (store.quickDropSession == null) {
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
        // Left D-pad Navigation Rail
        Column(
            modifier = Modifier
                .width(220.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(24.dp))
                .background(TV_RAIL_BG)
                .border(1.dp, Color.White.copy(alpha = 0.07f), RoundedCornerShape(24.dp))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(TrustDropColors.Accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Tv, contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("TrustDrop TV", fontWeight = FontWeight.W800, fontSize = 15.sp, color = Color.White)
                    Text(
                        currentDev?.name ?: "Android TV",
                        fontSize = 11.sp,
                        color = Color(0xFF98A7C3),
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
                label = "History (${store.transferHistory.size})",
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
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xFF182236))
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
                    color = Color(0xFFB5C2D9),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        // Right Main TV Content Stage
        Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
            // Top Header Row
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
                            selectedSection == 2 -> "Transfer History"
                            else -> "TV Pairing & Household Sharing"
                        },
                        fontSize = 24.sp,
                        fontWeight = FontWeight.W800,
                        color = Color.White,
                    )
                    Text(
                        text = "${store.activeTransfers.size} active · ${store.transferHistory.size} received/sent",
                        fontSize = 13.sp,
                        color = Color(0xFF98A7C3),
                    )
                }
                TvActionButton(
                    label = if (store.isRefreshing) "Refreshing…" else "Refresh",
                    icon = Icons.Rounded.Refresh,
                    containerColor = Color(0xFF1D273D),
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
        // Quick Drop QR Card
        Column(
            modifier = Modifier
                .width(310.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(22.dp))
                .background(TV_CARD_BG)
                .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(22.dp))
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Bolt, contentDescription = null, tint = TrustDropColors.AccentSoft, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Quick Receive QR", fontWeight = FontWeight.W700, fontSize = 16.sp, color = Color.White)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Any phone can open Quick Transfer → Send & scan to drop files right here",
                fontSize = 12.sp,
                color = Color(0xFF98A7C3),
            )
            Spacer(Modifier.height(14.dp))
            val quick = store.quickDropSession
            if (quick != null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color.White)
                        .padding(12.dp),
                ) {
                    QrCode(content = quick.qrPayload, size = 185.dp)
                }
            } else {
                Box(modifier = Modifier.size(185.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = TrustDropColors.AccentSoft)
                }
            }
            Spacer(Modifier.weight(1f))
            TvActionButton(
                label = "Refresh Quick QR",
                icon = Icons.Rounded.Refresh,
                containerColor = Color(0xFF202B42),
                modifier = Modifier.fillMaxWidth(),
                onClick = { store.generateQuickDropSession() },
            )
        }

        // Right Column: Active Transfers & Recent Drops
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxHeight(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 12.dp),
        ) {
            item {
                Text("Live Transfers", fontWeight = FontWeight.W700, fontSize = 16.sp, color = Color(0xFFD6E0F5))
            }
            if (store.activeTransfers.isEmpty()) {
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(TV_CARD_BG)
                            .padding(22.dp),
                    ) {
                        Text("Waiting for incoming files", fontWeight = FontWeight.W700, fontSize = 16.sp, color = Color.White)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "Files sent from your paired phones, shared household phones, or Quick Transfer QR appear here automatically and save to Downloads/TrustDrop.",
                            fontSize = 13.sp,
                            color = Color(0xFF98A7C3),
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
                    Text("Latest Received / Sent", fontWeight = FontWeight.W700, fontSize = 16.sp, color = Color(0xFFD6E0F5))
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
    var files by remember { mutableStateOf(emptyList<PickedFileItem>()) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            val picked = store.pickFilesFromUris(uris, copyToCache = false)
            if (picked.isNotEmpty()) files = picked + files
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
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            TvActionButton(
                label = if (files.isEmpty()) "Pick Files from TV Storage" else "Add More Files (${files.size} selected)",
                icon = Icons.Rounded.FolderOpen,
                containerColor = TrustDropColors.Accent,
                onClick = { picker.launch(arrayOf("*/*")) },
            )
            if (files.isNotEmpty()) {
                Text(
                    text = files.joinToString { it.name },
                    color = Color(0xFFD0DCF2),
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                TvActionButton(
                    label = "Clear",
                    icon = Icons.Rounded.Close,
                    containerColor = Color(0xFF28202B),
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
                    .clip(RoundedCornerShape(20.dp))
                    .background(TV_CARD_BG)
                    .padding(24.dp),
            ) {
                Text("No destination devices yet", fontWeight = FontWeight.W700, fontSize = 16.sp, color = Color.White)
                Text(
                    "Your phones and trusted contacts will appear here once online or synced.",
                    fontSize = 13.sp,
                    color = Color(0xFF98A7C3),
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
                            .clip(RoundedCornerShape(18.dp))
                            .background(TV_CARD_BG)
                            .tvFocusable {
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
                            Text("$username · ${if (dev.isOnline) "Online" else dev.lastSeen}", fontSize = 12.sp, color = if (dev.isOnline) TrustDropColors.Online else Color(0xFF98A7C3))
                        }
                        StatusBadgePill(if (files.isEmpty()) "Pick File First" else "Send ${files.size}", TrustDropColors.AccentSoft)
                    }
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
                .clip(RoundedCornerShape(20.dp))
                .background(TV_CARD_BG)
                .padding(24.dp),
        ) {
            Text("No transfers recorded on this TV yet", fontWeight = FontWeight.W700, fontSize = 17.sp, color = Color.White)
            Spacer(Modifier.height(4.dp))
            Text("Send a photo, video, APK, or document from your phone to see it here.", fontSize = 13.sp, color = Color(0xFF98A7C3))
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
        TvActionButton(label = "Back to History", icon = Icons.Rounded.Close, containerColor = TV_CARD_BG, onClick = onBack)
        return
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(22.dp))
            .background(TV_CARD_BG)
            .padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(item.fileName, fontWeight = FontWeight.W800, fontSize = 20.sp, color = Color.White)
        Text("From/To: ${item.peerName} (${item.deviceName})", color = Color(0xFFB5C2D9), fontSize = 14.sp)
        Text("Size: ${item.fileSizeLabel} · Path: ${item.path.label} · Status: ${item.state.label}", color = Color(0xFFB5C2D9), fontSize = 14.sp)
        Text("Integrity: ${if (item.sha256Verified) "SHA-256 Verified" else "Unverified"} · Recorded: ${item.timestamp}", color = TrustDropColors.TransferSuccess, fontSize = 14.sp)
        Text("Transfer ID: ${item.transferId}", color = Color(0xFF8C9BB8), fontSize = 12.sp)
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
                containerColor = Color(0xFF202B42),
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

    var confirmUnpair by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier.fillMaxSize(),
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(22.dp))
                .background(TV_CARD_BG)
                .padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Device & Account", fontWeight = FontWeight.W700, fontSize = 18.sp, color = Color.White)
            Text("Account: ${store.userProfile.displayName} (${store.userProfile.username})", color = Color(0xFFB8C6DE), fontSize = 14.sp)
            Text("Invite Code: ${store.userProfile.inviteCode.ifBlank { "—" }}", color = Color(0xFFB8C6DE), fontSize = 14.sp)
            Text("Registered Devices: ${store.myDevices.count { !it.isRevoked }}", color = Color(0xFFB8C6DE), fontSize = 14.sp)

            val sharedMembers = if (!currentDeviceId.isNullOrBlank()) store.sharedMembersByDevice[currentDeviceId].orEmpty() else emptyList()
            if (sharedMembers.isNotEmpty()) {
                Text("Household Members (${sharedMembers.size})", fontWeight = FontWeight.W700, fontSize = 14.sp, color = TrustDropColors.AccentSoft)
                sharedMembers.take(4).forEach { m ->
                    Text("• ${m.displayName} (${m.username}) · ${m.role}", color = Color(0xFFD0DCF2), fontSize = 13.sp)
                }
            }

            Spacer(Modifier.weight(1f))
            if (!confirmUnpair) {
                TvActionButton(
                    label = "Unpair / Reset This TV",
                    icon = Icons.Rounded.Close,
                    containerColor = Color(0xFF2D1F27),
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
                        containerColor = Color(0xFF202B42),
                        onClick = { confirmUnpair = false },
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .width(320.dp)
                .clip(RoundedCornerShape(22.dp))
                .background(TV_CARD_BG)
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Share, contentDescription = null, tint = TrustDropColors.AccentSoft, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Share TV Access QR", fontWeight = FontWeight.W700, fontSize = 16.sp, color = Color.White)
            }
            Text(
                "Other family phones can scan this from Scan QR to add this TV to their My Devices",
                fontSize = 12.sp,
                color = Color(0xFF98A7C3),
            )
            val shareQr = store.activeShareQrPayload
            if (shareQr != null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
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
                    containerColor = Color(0xFF202B42),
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
            .clip(RoundedCornerShape(18.dp))
            .background(TV_CARD_BG)
            .border(1.dp, TrustDropColors.AccentSoft.copy(alpha = 0.4f), RoundedCornerShape(18.dp))
            .padding(16.dp),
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
                Text(transfer.fileName, fontWeight = FontWeight.W700, fontSize = 15.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("${transfer.peerName} (${transfer.deviceName}) · $pct% · ${transfer.speedLabel} · ETA ${transfer.etaLabel}", fontSize = 12.sp, color = Color(0xFFA7B5CF))
            }
        }
        Spacer(Modifier.height(10.dp))
        LinearProgressIndicator(
            progress = { transfer.progress },
            modifier = Modifier.fillMaxWidth().height(7.dp).clip(CircleShape),
            color = TrustDropColors.Accent,
            trackColor = Color(0xFF27324A),
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvActionButton(
                label = if (transfer.state == TransferState.PAUSED) "Resume" else "Pause",
                icon = if (transfer.state == TransferState.PAUSED) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                containerColor = Color(0xFF202B42),
                onClick = onTogglePause,
            )
            TvActionButton(
                label = "Cancel",
                icon = Icons.Rounded.Close,
                containerColor = Color(0xFF2D1F27),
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
            .clip(RoundedCornerShape(16.dp))
            .background(TV_CARD_BG)
            .tvFocusable(onClick = onClick)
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
            Text("${item.peerName} (${item.deviceName}) · ${item.fileSizeLabel} · ${item.path.label}", fontSize = 12.sp, color = Color(0xFFA7B5CF), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (item.sha256Verified) {
            Icon(Icons.Rounded.Verified, contentDescription = null, tint = TrustDropColors.TransferSuccess, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(item.timestamp, fontSize = 12.sp, color = Color(0xFF8C9BB8))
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) TrustDropColors.Accent else Color.Transparent)
            .tvFocusable(shape = RoundedCornerShape(14.dp), onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = if (selected) Color.White else Color(0xFF9FB0CE), modifier = Modifier.size(19.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            text = label,
            fontSize = 14.sp,
            fontWeight = if (selected) FontWeight.W700 else FontWeight.W500,
            color = if (selected) Color.White else Color(0xFFD6E0F5),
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
    Row(
        modifier = modifier
            .height(44.dp)
            .clip(CircleShape)
            .background(containerColor)
            .tvFocusable(shape = CircleShape, onClick = onClick)
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = contentColor, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, fontSize = 14.sp, fontWeight = FontWeight.W700, color = contentColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Modifier.tvFocusable(
    shape: Shape = RoundedCornerShape(16.dp),
    onClick: () -> Unit,
): Modifier {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) 1.03f else 1f, tween(140), label = "tvScale")
    val borderColor by animateColorAsState(
        if (focused) Color.White else Color.Transparent,
        tween(140),
        label = "tvBorder",
    )
    return this
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .border(if (focused) 2.5.dp else 0.dp, borderColor, shape)
        .onFocusChanged { focused = it.isFocused }
        .clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            onClick = onClick,
        )
        .focusable()
}
