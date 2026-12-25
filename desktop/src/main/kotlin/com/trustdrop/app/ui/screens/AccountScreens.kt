package com.trustdrop.app.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.Brightness4
import androidx.compose.material.icons.rounded.Cached
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import com.trustdrop.app.platform.DesktopFilePicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.rememberCoroutineScope
import com.trustdrop.app.platform.PlatformInfo
import com.trustdrop.app.platform.WindowsShellIntegration
import java.net.URLDecoder
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trustdrop.app.data.DeviceType
import com.trustdrop.app.data.NotificationKind
import com.trustdrop.app.data.TransferPermission
import com.trustdrop.app.data.UserDevice
import com.trustdrop.app.state.TrustDropStore
import com.trustdrop.app.ui.components.AvatarCircle
import com.trustdrop.app.ui.components.EmptyStateCard
import com.trustdrop.app.ui.components.GroupedCard
import com.trustdrop.app.ui.components.GroupedDivider
import com.trustdrop.app.ui.components.GroupedRow
import com.trustdrop.app.ui.components.GroupedToggleRow
import com.trustdrop.app.ui.components.LargePageHeader
import com.trustdrop.app.ui.components.PAGE_GUTTER
import com.trustdrop.app.ui.components.PillSegmentedControl
import com.trustdrop.app.ui.components.PrimaryCapsuleButton
import com.trustdrop.app.ui.components.QrCode
import com.trustdrop.app.ui.components.QrScannerPanel
import com.trustdrop.app.ui.components.SecondaryCapsuleButton
import com.trustdrop.app.ui.components.SectionHeader
import com.trustdrop.app.ui.components.ShimmerSkeletonCard
import com.trustdrop.app.ui.components.StatusBadgePill
import com.trustdrop.app.ui.components.TrustDropPullToRefresh
import com.trustdrop.app.ui.theme.LocalIsDarkTheme
import com.trustdrop.app.ui.theme.ThemeMode
import com.trustdrop.app.ui.theme.TrustDropColors

@Composable
fun NotificationsScreen(
    store: TrustDropStore,
    contentPadding: PaddingValues,
) {
    TrustDropPullToRefresh(
        isRefreshing = store.isRefreshing,
        onRefresh = { store.manualRefresh() },
        topPadding = contentPadding.calculateTopPadding(),
    ) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        item {
            LargePageHeader(
                title = "Notifications",
                subtitle = "Friend requests, incoming drops & device security",
            )
            Spacer(Modifier.height(8.dp))
            SectionHeader(
                title = "Recent Alerts",
                actionLabel = "Mark all read",
                onAction = { store.markAllNotificationsRead() },
            )
        }
        if (store.isInitialLoading && store.notifications.isEmpty()) {
            item {
                ShimmerSkeletonCard(rowCount = 3)
            }
        } else if (store.notifications.isEmpty()) {
            item {
                EmptyStateCard(
                    icon = Icons.Rounded.Notifications,
                    title = "All caught up",
                    description = "Friend requests, transfer alerts, and device events appear here.",
                )
            }
        } else {
            item {
                GroupedCard {
                    store.notifications.forEachIndexed { idx, notif ->
                        if (idx > 0) GroupedDivider()
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (notif.unread) {
                                    Box(
                                        Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(TrustDropColors.AccentSoft),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                }
                                Text(
                                    notif.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontSize = 15.sp,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    notif.timestamp,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            Text(
                                notif.body,
                                style = MaterialTheme.typography.bodyMedium,
                                fontSize = 13.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (notif.kind == NotificationKind.FRIEND_REQUEST && notif.relatedContactId != null) {
                                Spacer(Modifier.height(10.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(TrustDropColors.Accent)
                                            .clickable { store.acceptFriendRequest(notif.relatedContactId) }
                                            .padding(horizontal = 14.dp, vertical = 7.dp),
                                    ) {
                                        Text("Accept", style = MaterialTheme.typography.labelMedium, color = Color.White)
                                    }
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                            .clickable { store.rejectFriendRequest(notif.relatedContactId) }
                                            .padding(horizontal = 14.dp, vertical = 7.dp),
                                    ) {
                                        Text("Decline", style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
fun ProfileScreen(
    store: TrustDropStore,
    contentPadding: PaddingValues,
    onOpenDevices: () -> Unit,
    onOpenSecurity: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    var showEditUsername by remember { mutableStateOf(false) }
    var showMyQr by remember { mutableStateOf(false) }
    var qrInitialTab by remember { mutableIntStateOf(0) }

    TrustDropPullToRefresh(
        isRefreshing = store.isRefreshing,
        onRefresh = { store.manualRefresh() },
        topPadding = contentPadding.calculateTopPadding(),
    ) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        item {
            LargePageHeader(title = "Profile")
            Spacer(Modifier.height(10.dp))
        }
        item {
            GroupedCard(accentGlow = TrustDropColors.Accent) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AvatarCircle(
                        initials = store.userProfile.displayName,
                        size = 62.dp,
                        isOnline = true,
                        isAccent = true,
                    )
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(store.userProfile.displayName, style = MaterialTheme.typography.titleLarge)
                        Text(
                            store.userProfile.username,
                            style = MaterialTheme.typography.titleMedium,
                            color = if (LocalIsDarkTheme.current) TrustDropColors.AccentSoft else TrustDropColors.Accent,
                        )
                        Text(
                            "User ID: ${store.userProfile.userId}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(18.dp))
            SectionHeader(title = "Google Account & Sync")
            GroupedCard {
                GroupedRow(
                    icon = Icons.Rounded.AccountCircle,
                    title = if (store.linkedGoogleEmail != null) "Google Account Connected" else "Sign in with Google",
                    subtitle = if (store.linkedGoogleEmail != null) {
                        "Synced to ${store.linkedGoogleEmail} across your Phone & ${PlatformInfo.osLabel} devices"
                    } else {
                        "Open default browser to sign in with Gmail & unify devices"
                    },
                    value = store.linkedGoogleEmail ?: "Sign in",
                    iconTint = if (store.linkedGoogleEmail != null) TrustDropColors.Online else TrustDropColors.AccentSoft,
                    onClick = { store.linkGoogleAccount() },
                )
            }
        }

        item {
            Spacer(Modifier.height(18.dp))
            SectionHeader(title = "Identity")
            GroupedCard {
                GroupedRow(
                    icon = Icons.Rounded.Edit,
                    title = "Edit Username",
                    subtitle = "Friendships & devices survive username edits",
                    value = store.userProfile.username,
                    onClick = { showEditUsername = true },
                )
                GroupedDivider()
                GroupedRow(
                    icon = Icons.Rounded.ContentCopy,
                    title = "Copy Permanent User ID",
                    subtitle = store.userProfile.userId,
                    showChevron = false,
                    onClick = {
                        clipboard.setText(AnnotatedString(store.userProfile.userId))
                        store.showMessage("User ID copied")
                    },
                )
                GroupedDivider()
                GroupedRow(
                    icon = Icons.Rounded.QrCode2,
                    title = "Show My TrustDrop QR",
                    subtitle = "Invite code ${store.userProfile.inviteCode}",
                    onClick = {
                        qrInitialTab = 0
                        showMyQr = true
                    },
                )
                GroupedDivider()
                GroupedRow(
                    icon = Icons.Rounded.QrCodeScanner,
                    title = "Scan Peer or TV QR",
                    subtitle = "Add trusted device or pair Android TV",
                    onClick = {
                        qrInitialTab = 1
                        showMyQr = true
                    },
                )
            }
        }

        item {
            Spacer(Modifier.height(18.dp))
            SectionHeader(title = "Account & App")
            GroupedCard {
                GroupedRow(
                    icon = Icons.Rounded.Devices,
                    title = "Device Management",
                    subtitle = "Phones, Android TV & cryptographic keys",
                    value = "${store.myDevices.count { !it.isRevoked }}",
                    onClick = onOpenDevices,
                )
                GroupedDivider()
                GroupedRow(
                    icon = Icons.Rounded.Shield,
                    title = "Security & Trust",
                    subtitle = "Keystore identity, transport & verification",
                    onClick = onOpenSecurity,
                )
                GroupedDivider()
                GroupedRow(
                    icon = Icons.Rounded.Settings,
                    title = "Settings",
                    subtitle = "Theme, liquid glass, transfer & storage",
                    onClick = onOpenSettings,
                )
            }
        }
    }
    }

    if (showEditUsername) {
        EditUsernameDialog(
            store = store,
            onDismiss = { showEditUsername = false },
        )
    }

    if (showMyQr) {
        MyQrSheet(
            store = store,
            onDismiss = { showMyQr = false },
            initialTab = qrInitialTab,
        )
    }
}

@Composable
fun DeviceManagementScreen(
    store: TrustDropStore,
    contentPadding: PaddingValues,
) {
    var renameTarget by remember { mutableStateOf<UserDevice?>(null) }
    var renameValue by remember { mutableStateOf("") }
    var shareTarget by remember { mutableStateOf<UserDevice?>(null) }
    var showTvPairDialog by remember { mutableStateOf(false) }
    var tvNameInput by remember { mutableStateOf("Bedroom Android TV") }

    TrustDropPullToRefresh(
        isRefreshing = store.isRefreshing,
        onRefresh = { store.manualRefresh() },
        topPadding = contentPadding.calculateTopPadding(),
    ) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        item {
            LargePageHeader(
                title = "Devices",
                subtitle = "Independent ED25519 keys per device",
            )
            Spacer(Modifier.height(10.dp))
            Box(Modifier.padding(horizontal = PAGE_GUTTER)) {
                PrimaryCapsuleButton(
                    label = "Pair Android TV via QR",
                    containerColor = TrustDropColors.Accent,
                    contentColor = Color.White,
                    onClick = { showTvPairDialog = true },
                    leading = { Icon(Icons.Rounded.Tv, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp)) },
                )
            }
            Spacer(Modifier.height(16.dp))
        }

        item {
            GroupedCard {
                store.myDevices.forEachIndexed { idx, device ->
                    if (idx > 0) GroupedDivider()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = when (device.type) {
                                        DeviceType.PHONE -> Icons.Rounded.PhoneAndroid
                                        DeviceType.ANDROID_TV -> Icons.Rounded.Tv
                                        DeviceType.DESKTOP -> Icons.Rounded.Computer
                                    },
                                    contentDescription = null,
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(device.name, style = MaterialTheme.typography.titleMedium, fontSize = 15.sp)
                                    if (device.isCurrentDevice) {
                                        Spacer(Modifier.width(6.dp))
                                        StatusBadgePill("This device", TrustDropColors.AccentSoft)
                                    } else if (device.isShared) {
                                        Spacer(Modifier.width(6.dp))
                                        StatusBadgePill("Shared TV", TrustDropColors.AccentSoft)
                                    }
                                }
                                Text(
                                    "${device.type.label} · ${if (device.isShared) "Shared access · " else ""}${device.lastSeen}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontSize = 12.sp,
                                    color = when {
                                        device.isRevoked -> TrustDropColors.Error
                                        device.isOnline -> TrustDropColors.Online
                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                )
                            }
                            if (device.isRevoked) {
                                StatusBadgePill("Revoked", TrustDropColors.Error)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(
                            device.publicKeyFingerprint,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (device.isOwner && !device.isShared) {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                        .clickable {
                                            renameTarget = device
                                            renameValue = device.name
                                        }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text("Rename", style = MaterialTheme.typography.labelSmall)
                                }
                                if (device.type == DeviceType.ANDROID_TV && !device.isRevoked) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(TrustDropColors.Accent.copy(alpha = 0.2f))
                                            .clickable { shareTarget = device }
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Rounded.Share, contentDescription = null, tint = TrustDropColors.AccentSoft, modifier = Modifier.size(13.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("Share TV", style = MaterialTheme.typography.labelSmall, color = TrustDropColors.AccentSoft)
                                        }
                                    }
                                }
                                if (!device.isCurrentDevice && !device.isRevoked) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(TrustDropColors.Warning.copy(alpha = 0.16f))
                                            .clickable { store.revokeDevice(device.deviceId) }
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Text("Revoke Access", style = MaterialTheme.typography.labelSmall, color = TrustDropColors.Warning)
                                    }
                                }
                                if (!device.isCurrentDevice) {
                                    Box(
                                        modifier = Modifier
                                            .clip(CircleShape)
                                            .background(TrustDropColors.Error.copy(alpha = 0.16f))
                                            .clickable { store.removeDevice(device.deviceId) }
                                            .padding(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Text("Remove", style = MaterialTheme.typography.labelSmall, color = TrustDropColors.Error)
                                    }
                                }
                            } else {
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(TrustDropColors.Error.copy(alpha = 0.16f))
                                        .clickable { store.removeDevice(device.deviceId) }
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text("Leave Shared TV", style = MaterialTheme.typography.labelSmall, color = TrustDropColors.Error)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    }

    renameTarget?.let { target ->
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename Device") },
            text = {
                OutlinedTextField(
                    value = renameValue,
                    onValueChange = { renameValue = it },
                    label = { Text("Device name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        store.renameDevice(target.deviceId, renameValue)
                        renameTarget = null
                    },
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { renameTarget = null }) { Text("Cancel") } },
        )
    }

    shareTarget?.let { target ->
        var userInput by remember(target.deviceId) { mutableStateOf("") }
        LaunchedEffect(target.deviceId) {
            store.loadSharedDeviceMembers(target.deviceId)
            store.createShareTvQr(target.deviceId)
        }
        val members = store.sharedMembersByDevice[target.deviceId].orEmpty()
        AlertDialog(
            onDismissRequest = { shareTarget = null },
            title = { Text("Share ${target.name}") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "Other household users can scan this QR from Scan QR to add this TV to their My Devices without seeing your phone.",
                        style = MaterialTheme.typography.bodyMedium,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(12.dp))
                    QrCode(
                        content = store.activeShareQrPayload ?: "trustdrop://pair-tv/${target.deviceId}",
                        size = 160.dp,
                    )
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = userInput,
                        onValueChange = { userInput = it },
                        label = { Text("Or add @username / invite code") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(6.dp))
                    TextButton(
                        enabled = userInput.isNotBlank(),
                        onClick = {
                            store.shareDeviceWithUser(target.deviceId, userInput)
                            userInput = ""
                        },
                    ) { Text("Grant Shared TV Access") }
                    if (members.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "Shared With",
                            style = MaterialTheme.typography.labelMedium,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(4.dp))
                        members.forEach { member ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(member.displayName, style = MaterialTheme.typography.titleMedium, fontSize = 13.sp)
                                    Text(member.username, style = MaterialTheme.typography.bodyMedium, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = { store.revokeSharedMember(target.deviceId, member.userId) }) {
                                    Icon(Icons.Rounded.Close, contentDescription = "Remove shared access", tint = TrustDropColors.Error, modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { store.createShareTvQr(target.deviceId) }) { Text("New QR") }
            },
            dismissButton = {
                TextButton(onClick = { shareTarget = null }) { Text("Done") }
            },
        )
    }

    if (showTvPairDialog) {
        var tvMode by remember { mutableIntStateOf(0) }
        AlertDialog(
            onDismissRequest = { showTvPairDialog = false },
            title = { Text("Pair Android TV") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    PillSegmentedControl(
                        options = listOf("Scan TV QR", "Show Phone QR"),
                        selectedIndex = tvMode,
                        onSelect = { tvMode = it },
                    )
                    Spacer(Modifier.height(14.dp))
                    if (tvMode == 0) {
                        QrScannerPanel(
                            prompt = "Enter or scan the pairing token shown on your Android TV screen",
                            codePlaceholder = "tvpair_... or trustdrop://pair-tv/...",
                            primaryActionLabel = "Pair TV Device",
                            onPayloadDetected = { payload ->
                                val raw = payload.trim()
                                val token = when {
                                    raw.startsWith("trustdrop://pair-tv/", ignoreCase = true) ->
                                        raw.substringAfter("trustdrop://pair-tv/").substringBefore("?").trim()
                                    raw.startsWith("tvpair_", ignoreCase = true) -> raw
                                    else -> ""
                                }
                                val rawQueryName = raw.substringAfter("name=", "")
                                    .substringBefore("&")
                                val queryName = runCatching { URLDecoder.decode(rawQueryName, "UTF-8") }
                                    .getOrDefault(rawQueryName.replace("%20", " "))
                                    .trim()
                                val cleanName = queryName.ifBlank { tvNameInput }
                                if (token.isNotBlank()) {
                                    store.pairTv(cleanName, token)
                                    showTvPairDialog = false
                                } else {
                                    store.handleScannedQrPayload(raw)
                                    showTvPairDialog = false
                                }
                            },
                        )
                    } else {
                        QrCode(content = "trustdrop://pair-tv/${store.userProfile.userId}", size = 160.dp)
                        Spacer(Modifier.height(12.dp))
                        OutlinedTextField(
                            value = tvNameInput,
                            onValueChange = { tvNameInput = it },
                            label = { Text("TV Name") },
                            singleLine = true,
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = { TextButton(onClick = { showTvPairDialog = false }) { Text("Close") } },
        )
    }
}

@Composable
fun SecurityScreen(
    store: TrustDropStore,
    contentPadding: PaddingValues,
) {
    var showRecoveryDialog by remember { mutableStateOf(false) }
    var showApproveDeviceDialog by remember { mutableStateOf(false) }

    TrustDropPullToRefresh(
        isRefreshing = store.isRefreshing,
        onRefresh = { store.manualRefresh() },
        topPadding = contentPadding.calculateTopPadding(),
    ) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        item {
            LargePageHeader(
                title = "Security",
                subtitle = "Device identity, transport & trust enforcement",
            )
            Spacer(Modifier.height(10.dp))
        }
        item {
            GroupedCard {
                GroupedRow(
                    icon = Icons.Rounded.Key,
                    title = "Hardware Keystore Identity",
                    subtitle = "Private key locked on device · ED25519",
                    value = "Active",
                    iconTint = TrustDropColors.Online,
                    showChevron = false,
                )
                GroupedDivider()
                GroupedRow(
                    icon = Icons.Rounded.Lock,
                    title = "Encrypted Transport",
                    subtitle = "HTTPS + WSS signalling + encrypted WebRTC DataChannel",
                    value = "TLS 1.3",
                    showChevron = false,
                )
                GroupedDivider()
                GroupedToggleRow(
                    icon = Icons.Rounded.VerifiedUser,
                    title = "Verify SHA-256 Integrity",
                    subtitle = "Verify file hash before marking transfer complete",
                    checked = store.settings.autoVerifySha256,
                    onCheckedChange = { checked -> store.updateSettings { it.copy(autoVerifySha256 = checked) } },
                )
                GroupedDivider()
                GroupedToggleRow(
                    icon = Icons.Rounded.Devices,
                    title = "Auto-Accept From My Devices",
                    subtitle = "Skip prompt for your own verified devices",
                    checked = store.settings.autoAcceptOwnDevices,
                    onCheckedChange = { checked -> store.updateSettings { it.copy(autoAcceptOwnDevices = checked) } },
                )
            }
        }
        item {
            Spacer(Modifier.height(18.dp))
            SectionHeader(title = "Account Backup & Restore")
            GroupedCard {
                GroupedRow(
                    icon = Icons.Rounded.Key,
                    title = "Recovery Key & Backup QR",
                    subtitle = "Restore @username, contacts & groups after uninstall",
                    value = if (store.currentRecoveryKey != null) "Saved" else if (store.hasRecoveryKeyOnServer) "Active" else "Set Up",
                    iconTint = TrustDropColors.AccentSoft,
                    onClick = { showRecoveryDialog = true },
                )
                GroupedDivider()
                GroupedRow(
                    icon = Icons.Rounded.QrCodeScanner,
                    title = "Approve Another Device",
                    subtitle = "Scan QR or enter 6-digit code from a reinstalled phone/TV",
                    value = "Link",
                    iconTint = TrustDropColors.Online,
                    onClick = { showApproveDeviceDialog = true },
                )
                GroupedDivider()
                GroupedRow(
                    icon = Icons.Rounded.AccountCircle,
                    title = if (store.linkedGoogleEmail != null) "Google Account Synced" else "Link Google Account",
                    subtitle = if (store.linkedGoogleEmail != null) {
                        "Same Google account (${store.linkedGoogleEmail}) auto-trusts own devices"
                    } else {
                        "Open default browser to unify Phone & ${PlatformInfo.osLabel} devices"
                    },
                    value = store.linkedGoogleEmail ?: "Link",
                    iconTint = if (store.linkedGoogleEmail != null) TrustDropColors.Online else TrustDropColors.AccentSoft,
                    onClick = { store.linkGoogleAccount() },
                )
            }
        }
        item {
            Spacer(Modifier.height(18.dp))
            SectionHeader(title = "Default New-Contact Policy")
            Box(Modifier.padding(horizontal = PAGE_GUTTER)) {
                val policies = listOf(TransferPermission.ASK_EVERY_TIME, TransferPermission.ALWAYS_ACCEPT)
                PillSegmentedControl(
                    options = policies.map { it.label },
                    selectedIndex = policies.indexOf(store.settings.defaultPermission).coerceAtLeast(0),
                    onSelect = { idx ->
                        store.updateSettings { it.copy(defaultPermission = policies[idx]) }
                    },
                )
            }
        }
    }
    }

    if (showRecoveryDialog) {
        RecoveryKeyBackupDialog(store = store, onDismiss = { showRecoveryDialog = false })
    }
    if (showApproveDeviceDialog) {
        ApproveDeviceLinkDialog(store = store, onDismiss = { showApproveDeviceDialog = false })
    }
}

@Composable
fun SettingsScreen(
    store: TrustDropStore,
    contentPadding: PaddingValues,
) {
    var showRecoveryDialog by remember { mutableStateOf(false) }
    var showTermsDialog by remember { mutableStateOf(false) }
    var showPrivacyDialog by remember { mutableStateOf(false) }
    var showDeleteFormDialog by remember { mutableStateOf(false) }
    var isPickerOpen by remember { mutableStateOf(false) }
    val uiScope = rememberCoroutineScope()

    TrustDropPullToRefresh(
        isRefreshing = store.isRefreshing,
        onRefresh = { store.manualRefresh() },
        topPadding = contentPadding.calculateTopPadding(),
    ) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        item {
            LargePageHeader(
                title = "Settings",
                subtitle = "Bitcord Liquid Glass aesthetic & TrustDrop preferences",
            )
            Spacer(Modifier.height(10.dp))
        }
        item {
            SectionHeader(title = "Appearance")
            Box(Modifier.padding(horizontal = PAGE_GUTTER)) {
                PillSegmentedControl(
                    options = ThemeMode.entries.map { it.label },
                    selectedIndex = ThemeMode.entries.indexOf(store.settings.themeMode),
                    onSelect = { idx -> store.updateThemeMode(ThemeMode.entries[idx]) },
                )
            }
            Spacer(Modifier.height(12.dp))
            GroupedCard {
                GroupedToggleRow(
                    icon = Icons.Rounded.AutoAwesome,
                    title = "Liquid Glass Navigation",
                    subtitle = "Frosted refractive floating pill bar & top controls",
                    checked = store.settings.liquidGlassEnabled,
                    onCheckedChange = { checked -> store.updateSettings { it.copy(liquidGlassEnabled = checked) } },
                )
                GroupedDivider()
                GroupedToggleRow(
                    icon = Icons.Rounded.BlurOn,
                    title = "Reduce Dynamic Blur",
                    subtitle = "Use crisp solid surfaces instead of live backdrop blur",
                    checked = store.settings.reduceBlur,
                    onCheckedChange = { checked -> store.updateSettings { it.copy(reduceBlur = checked) } },
                )
            }
        }

        item {
            Spacer(Modifier.height(18.dp))
            SectionHeader(title = "Transfer & Network")
            GroupedCard {
                GroupedToggleRow(
                    icon = Icons.Rounded.Wifi,
                    title = "Prefer Local LAN Direct",
                    subtitle = "Use direct LocalSend HTTP/multicast when on same Wi-Fi/LAN",
                    checked = store.settings.preferLanDirect,
                    onCheckedChange = { checked -> store.updateSettings { it.copy(preferLanDirect = checked) } },
                )
                GroupedDivider()
                GroupedToggleRow(
                    icon = Icons.Rounded.SwapHoriz,
                    title = "TURN Relay Fallback",
                    subtitle = "Route encrypted chunks via TURN when NAT traversal fails",
                    checked = store.settings.allowTurnFallback,
                    onCheckedChange = { checked -> store.updateSettings { it.copy(allowTurnFallback = checked) } },
                )
                GroupedDivider()
                GroupedToggleRow(
                    icon = Icons.Rounded.VerifiedUser,
                    title = "Verify SHA-256 Integrity",
                    subtitle = "Verify file hash before marking transfer complete",
                    checked = store.settings.autoVerifySha256,
                    onCheckedChange = { checked -> store.updateSettings { it.copy(autoVerifySha256 = checked) } },
                )
                GroupedDivider()
                GroupedToggleRow(
                    icon = Icons.Rounded.Devices,
                    title = "Auto-Accept Own Devices",
                    subtitle = "Receive files automatically from Phone, TV & Desktop on same account",
                    checked = store.settings.autoAcceptOwnDevices,
                    onCheckedChange = { checked -> store.updateSettings { it.copy(autoAcceptOwnDevices = checked) } },
                )
                GroupedDivider()
                GroupedToggleRow(
                    icon = Icons.Rounded.Notifications,
                    title = "Desktop Notifications",
                    subtitle = if (PlatformInfo.isWindows) {
                        "Notify via Windows tray toast on incoming drops & completions"
                    } else {
                        "Notify via freedesktop/libnotify on incoming drops & completions"
                    },
                    checked = store.settings.notificationsEnabled,
                    onCheckedChange = { checked -> store.updateSettings { it.copy(notificationsEnabled = checked) } },
                )
                GroupedDivider()
                GroupedToggleRow(
                    icon = Icons.Rounded.Shield,
                    title = "Always Ready in Background",
                    subtitle = "Keep WebSocket & LAN discovery active in the ${PlatformInfo.osLabel} system tray",
                    checked = store.settings.alwaysReadyEnabled,
                    onCheckedChange = { checked -> store.setAlwaysReadyBackground(checked) },
                )
                GroupedDivider()
                GroupedToggleRow(
                    icon = Icons.Rounded.Devices,
                    title = "Minimize to Tray on Close",
                    subtitle = "Closing window keeps TrustDrop running quietly in tray",
                    checked = store.settings.minimizeToTrayOnClose,
                    onCheckedChange = { checked -> store.setMinimizeToTray(checked) },
                )
                GroupedDivider()
                GroupedToggleRow(
                    icon = Icons.Rounded.AutoAwesome,
                    title = "Launch on ${PlatformInfo.osLabel} Login",
                    subtitle = if (PlatformInfo.isWindows) {
                        "Auto-start TrustDrop minimized via Windows Startup"
                    } else {
                        "Auto-start TrustDrop minimized via ~/.config/autostart"
                    },
                    checked = store.settings.launchOnLogin,
                    onCheckedChange = { checked -> store.setLaunchOnLogin(checked) },
                )
                if (PlatformInfo.isWindows) {
                    var sendToEnabled by remember { mutableStateOf(WindowsShellIntegration.isSendToEnabled()) }
                    GroupedDivider()
                    GroupedToggleRow(
                        icon = Icons.Rounded.FolderOpen,
                        title = "Explorer \"Send to → TrustDrop\"",
                        subtitle = "Right-click any file in Windows Explorer to send with TrustDrop",
                        checked = sendToEnabled,
                        onCheckedChange = { checked ->
                            if (WindowsShellIntegration.setSendToEnabled(checked)) {
                                sendToEnabled = checked
                                store.showMessage(
                                    if (checked) "Added TrustDrop to Windows Explorer Send To menu"
                                    else "Removed TrustDrop from Windows Explorer Send To menu",
                                )
                            } else {
                                store.showError("Could not update Windows Explorer SendTo shortcut")
                            }
                        },
                    )
                }
                GroupedDivider()
                GroupedRow(
                    icon = Icons.Rounded.Notifications,
                    title = "Background Reachability",
                    subtitle = if (store.wsConnected) {
                        "Live WebSocket + LAN Multicast (224.0.0.167:53318) active"
                    } else if (store.settings.alwaysReadyEnabled) {
                        "Tray listener active · reconnecting live WebSocket"
                    } else {
                        "Live WebSocket active while app is open"
                    },
                    value = if (store.wsConnected) "Live WS + LAN" else if (store.settings.alwaysReadyEnabled) "Tray Ready" else "Standby",
                    iconTint = if (store.wsConnected || store.settings.alwaysReadyEnabled) TrustDropColors.Online else TrustDropColors.AccentSoft,
                    showChevron = false,
                )
            }
        }

        item {
            Spacer(Modifier.height(18.dp))
            SectionHeader(title = "Default New-Contact Policy")
            Box(Modifier.padding(horizontal = PAGE_GUTTER)) {
                val policies = listOf(TransferPermission.ASK_EVERY_TIME, TransferPermission.ALWAYS_ACCEPT)
                PillSegmentedControl(
                    options = policies.map { it.label },
                    selectedIndex = policies.indexOf(store.settings.defaultPermission).coerceAtLeast(0),
                    onSelect = { idx ->
                        store.updateSettings { it.copy(defaultPermission = policies[idx]) }
                    },
                )
            }
        }

        item {
            Spacer(Modifier.height(18.dp))
            SectionHeader(title = "Storage & About")
            GroupedCard {
                GroupedRow(
                    icon = Icons.Rounded.Storage,
                    title = "Download Folder",
                    subtitle = store.currentSaveLocationDisplay(),
                    value = "Change",
                    onClick = {
                        if (!isPickerOpen) {
                            isPickerOpen = true
                            uiScope.launch {
                                try {
                                    val picked = withContext(Dispatchers.IO) {
                                        DesktopFilePicker.pickDirectory(
                                            title = "Select TrustDrop Download Folder",
                                            initialDir = store.resolveSaveDirectory(),
                                        )
                                    }
                                    if (picked != null) {
                                        store.updateSaveDirectoryPath(picked.absolutePath)
                                    }
                                } finally {
                                    isPickerOpen = false
                                }
                            }
                        }
                    },
                )
                GroupedDivider()
                GroupedRow(
                    icon = Icons.Rounded.Info,
                    title = "Open Download Folder",
                    subtitle = if (PlatformInfo.isWindows) {
                        "View received files in Windows Explorer"
                    } else {
                        "View received files in your Linux file manager"
                    },
                    onClick = { store.openDownloadDirectory() },
                )
                GroupedDivider()
                GroupedRow(
                    icon = Icons.Rounded.DeleteOutline,
                    title = "Clear Transfer Cache",
                    subtitle = "Remove temporary chunk buffers",
                    value = "Clear",
                    onClick = { store.clearTransferCache() },
                )
                GroupedDivider()
                GroupedRow(
                    icon = Icons.Rounded.Info,
                    title = "TrustDrop ${PlatformInfo.osLabel} Client",
                    subtitle = "Ed25519 + REST + WebSocket + LocalSend LAN + WebRTC",
                    value = "v1.0",
                    showChevron = false,
                )
            }
        }

        item {
            Spacer(Modifier.height(18.dp))
            SectionHeader(title = "Account & Sync")
            GroupedCard {
                GroupedRow(
                    icon = Icons.Rounded.Refresh,
                    title = if (store.isBackendConnected) "Sync & Reconnect" else "Connect / Register Account",
                    subtitle = if (store.wsConnected) "Real-time delivery channel active" else "Tap to restore live delivery channel",
                    iconTint = if (store.wsConnected) TrustDropColors.Online else TrustDropColors.AccentSoft,
                    onClick = { store.reconnectOrSync() },
                )
                if (store.isBackendConnected) {
                    GroupedDivider()
                    GroupedRow(
                        icon = Icons.Rounded.AccountCircle,
                        title = if (store.linkedGoogleEmail != null) "Google Account Linked" else "Link Google Account",
                        subtitle = if (store.linkedGoogleEmail != null) {
                            "Phone & ${PlatformInfo.osLabel} signed into ${store.linkedGoogleEmail} auto-trust each other"
                        } else {
                            "Open default browser to sign in with Gmail & auto-sync devices"
                        },
                        value = store.linkedGoogleEmail ?: "Link Gmail",
                        iconTint = if (store.linkedGoogleEmail != null) TrustDropColors.Online else TrustDropColors.AccentSoft,
                        onClick = { store.linkGoogleAccount() },
                    )
                    GroupedDivider()
                    GroupedRow(
                        icon = Icons.Rounded.VerifiedUser,
                        title = "Account Passkeys",
                        subtitle = "Manage Passkeys from an Android device · synced to this account",
                        value = if (store.passkeyCount > 0) "${store.passkeyCount} active" else "Android only",
                        showChevron = false,
                    )
                    GroupedDivider()
                    GroupedRow(
                        icon = Icons.Rounded.Shield,
                        title = "Recovery Key & Backup QR",
                        subtitle = "View or rotate your TD-REC uninstall recovery key",
                        value = if (store.currentRecoveryKey != null) "Saved" else "Manage",
                        onClick = { showRecoveryDialog = true },
                    )
                    GroupedDivider()
                    GroupedRow(
                        icon = Icons.Rounded.Cached,
                        title = "Rotate Invite Code",
                        subtitle = "Generate new 60-bit code (invalidates old code)",
                        value = store.userProfile.inviteCode,
                        onClick = { store.rotateInviteCode() },
                    )
                    GroupedDivider()
                    GroupedRow(
                        icon = Icons.Rounded.DeleteOutline,
                        title = "Sign Out Device Session",
                        subtitle = "Return to onboarding or register another account",
                        onClick = { store.signOutToOnboarding() },
                    )
                }
            }
        }

        item {
            Spacer(Modifier.height(18.dp))
            SectionHeader(title = "Legal, Privacy & Data")
            GroupedCard {
                GroupedRow(
                    icon = Icons.Rounded.Info,
                    title = "Terms & Conditions",
                    subtitle = "Usage rules, user file responsibility & service disclaimers",
                    onClick = { showTermsDialog = true },
                )
                GroupedDivider()
                GroupedRow(
                    icon = Icons.Rounded.Lock,
                    title = "Privacy Policy",
                    subtitle = "Data collected, zero file-byte storage & permissions explained",
                    onClick = { showPrivacyDialog = true },
                )
                GroupedDivider()
                GroupedRow(
                    icon = Icons.Rounded.DeleteOutline,
                    title = "Request Data / Account Deletion",
                    subtitle = "Erase transfer history or permanently delete your TrustDrop account",
                    iconTint = TrustDropColors.Error,
                    onClick = { showDeleteFormDialog = true },
                )
            }
        }
    }
    }

    if (showRecoveryDialog) {
        RecoveryKeyBackupDialog(store = store, onDismiss = { showRecoveryDialog = false })
    }
    if (showTermsDialog) {
        TermsAndConditionsDialog(onDismiss = { showTermsDialog = false })
    }
    if (showPrivacyDialog) {
        PrivacyPolicyDialog(onDismiss = { showPrivacyDialog = false })
    }
    if (showDeleteFormDialog) {
        DataDeletionFormDialog(store = store, onDismiss = { showDeleteFormDialog = false })
    }
}

@Composable
private fun EditUsernameDialog(
    store: TrustDropStore,
    onDismiss: () -> Unit,
) {
    var input by remember { mutableStateOf("@" + store.userProfile.username.removePrefix("@")) }
    val available = store.isUsernameAvailable(input)
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Edit Username") },
        text = {
            Column {
                OutlinedTextField(
                    value = input.removePrefix("@"),
                    onValueChange = { raw ->
                        input = "@" + raw.replace("@", "").trimStart().take(23)
                    },
                    prefix = { Text("@", fontWeight = FontWeight.W700) },
                    label = { Text("Username") },
                    singleLine = true,
                    trailingIcon = {
                        IconButton(onClick = { input = TrustDropStore.generateRandomUsername() }) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Randomize")
                        }
                    },
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (available) "Available · Contacts & groups remain intact." else "Invalid or reserved username.",
                    style = MaterialTheme.typography.bodyMedium,
                    fontSize = 12.sp,
                    color = if (available) TrustDropColors.Online else TrustDropColors.Error,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = available,
                onClick = {
                    if (store.updateUsername(input)) onDismiss()
                },
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
private fun TermsAndConditionsDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Terms & Conditions") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Effective Date: December 11, 2026", fontWeight = FontWeight.W700, fontSize = 12.sp)
                Text(
                    "1. Acceptance of Terms\nBy creating or restoring a TrustDrop account, you agree to these Terms & Conditions and our Privacy Policy.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "2. User Responsibility for Shared Content\nYou are solely responsible for all files you send or receive. You agree not to share malware, illegal content, or copyrighted material without permission, and not to abuse signaling or discovery endpoints.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "3. Cryptography & Backup Responsibility\nYour device authenticates using an on-device hardware-backed Ed25519 keypair. Keep a Passkey, Recovery Key (TD-REC), or secondary trusted device linked if you want to restore your account after uninstalling.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "4. Direct Transfers & Availability\nTrustDrop routes transfers directly over local Wi-Fi HTTP, encrypted WebRTC DataChannels, or transient real-time relay frames when direct connectivity is blocked. Speed and wake reliability depend on network conditions and Android battery settings.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "5. Account Deletion\nYou may permanently erase your TrustDrop account or transfer history anytime from Settings → Request Data / Account Deletion or online at /delete-account.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun PrivacyPolicyDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Privacy Policy") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("Effective Date: December 11, 2026", fontWeight = FontWeight.W700, fontSize = 12.sp)
                Text(
                    "1. Zero File Content Retention\nTrustDrop does not upload, store, scan, or sell your transferred files on backend servers. Direct LAN and WebRTC transfers flow device-to-device with SHA-256 verification.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "2. Data Stored on Our Servers\n• Identity: @username, display name, permanent user ID, invite code.\n• Devices: Device name, type, public Ed25519 key & optional WebAuthn Passkey public key.\n• Recovery & Push: One-way SHA-256 hash of your Recovery Key and optional FCM token to wake closed devices.\n• History Metadata: File name, size, SHA-256 hash, transport path, and timestamp.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "3. Why Permissions Are Requested\n• Camera: QR scanning for trusted contacts, Quick Transfer, TV pairing, and device linking.\n• Wi-Fi & Multicast: Discovering local TrustDrop peers on the same Wi-Fi network.\n• Notifications & Foreground Service: Accepting incoming drops and keeping transfers alive when leaving the app.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    "4. Data Deletion & Retention\nYou can delete your transfer history or entire TrustDrop account immediately inside Settings → Request Data / Account Deletion, or on the web at trustdrop backend /delete-account.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}

@Composable
private fun DataDeletionFormDialog(
    store: TrustDropStore,
    onDismiss: () -> Unit,
) {
    var scopeChoice by remember { mutableStateOf("HISTORY_ONLY") }
    var selectedReason by remember { mutableStateOf("No longer using TrustDrop") }
    var feedback by remember { mutableStateOf("") }
    var confirmUsername by remember { mutableStateOf("") }
    var submittedResult by remember { mutableStateOf<com.trustdrop.app.data.DataDeletionResult?>(null) }

    val reasons = listOf(
        "No longer using TrustDrop",
        "Privacy / clear history",
        "Switching to new phone",
        "Other",
    )

    val handleClose: () -> Unit = {
        val res = submittedResult
        if (res != null && (res.scheduledForPermanentDeletion || res.accountDeleted)) {
            store.finalizeScheduledAccountDeletion()
        }
        onDismiss()
    }

    AlertDialog(
        onDismissRequest = handleClose,
        title = {
            Text(
                when {
                    submittedResult?.scheduledForPermanentDeletion == true -> "Account Deletion Scheduled (30 Days)"
                    submittedResult != null -> "Deletion Completed"
                    else -> "Request Data / Account Deletion"
                },
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val done = submittedResult
                if (done != null) {
                    if (done.scheduledForPermanentDeletion || done.accountDeleted) {
                        val dateText = done.deletionScheduledFor?.take(10)?.ifBlank { null } ?: "30 days from today"
                        Text(
                            text = "Your account will be permanently deleted on $dateText (${done.gracePeriodDays}-day grace period).\n\nIf you log back in within 30 days using your Passkey, Recovery Key, or another signed-in device, your deletion request will be automatically terminated and all your data will remain intact.\n\nReference ID: ${done.requestId}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.W600,
                            color = TrustDropColors.AccentSoft,
                        )
                    } else {
                        Text(
                            text = "Cleared ${done.deletedHistoryCount} history item(s) and ${done.deletedNotificationCount} alert(s).\nReference ID: ${done.requestId}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.W700,
                            color = TrustDropColors.Online,
                        )
                    }
                } else {
                    Text(
                        text = "Choose what data should be erased from TrustDrop servers (${store.userProfile.username}):",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { scopeChoice = "HISTORY_ONLY" },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = scopeChoice == "HISTORY_ONLY",
                            onClick = { scopeChoice = "HISTORY_ONLY" },
                        )
                        Column {
                            Text("Transfer History & Alerts Only", fontWeight = FontWeight.W600, fontSize = 14.sp)
                            Text("Clears server transfer logs & notifications; keeps account.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { scopeChoice = "FULL_ACCOUNT" },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(
                            selected = scopeChoice == "FULL_ACCOUNT",
                            onClick = { scopeChoice = "FULL_ACCOUNT" },
                        )
                        Column {
                            Text("Delete Entire Account & All Data", fontWeight = FontWeight.W700, fontSize = 14.sp, color = TrustDropColors.Error)
                            Text("Deletes permanently after a 30-day grace period. Log back in anytime within 30 days to cancel and keep all data.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }

                    Text("Reason", fontWeight = FontWeight.W600, fontSize = 13.sp)
                    reasons.forEach { reason ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { selectedReason = reason },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = selectedReason == reason,
                                onClick = { selectedReason = reason },
                            )
                            Text(reason, fontSize = 13.sp)
                        }
                    }

                    OutlinedTextField(
                        value = feedback,
                        onValueChange = { feedback = it.take(400) },
                        label = { Text("Optional notes") },
                        singleLine = false,
                        maxLines = 3,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    if (scopeChoice == "FULL_ACCOUNT") {
                        OutlinedTextField(
                            value = confirmUsername,
                            onValueChange = { confirmUsername = it.take(36) },
                            label = { Text("Type ${store.userProfile.username} to confirm") },
                            placeholder = { Text(store.userProfile.username) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (submittedResult != null) {
                TextButton(onClick = handleClose) {
                    Text(if (submittedResult?.scheduledForPermanentDeletion == true) "OK, Sign Out" else "Done")
                }
            } else {
                val canSubmit = !store.restoreBusy && (
                    scopeChoice == "HISTORY_ONLY" ||
                        confirmUsername.trim().equals(store.userProfile.username, ignoreCase = true)
                    )
                TextButton(
                    enabled = canSubmit,
                    onClick = {
                        store.requestDataDeletion(
                            scopeType = scopeChoice,
                            confirmUsername = confirmUsername.takeIf { scopeChoice == "FULL_ACCOUNT" },
                            reason = selectedReason,
                            feedback = feedback,
                        ) { res ->
                            submittedResult = res
                        }
                    },
                ) {
                    Text(
                        text = if (store.restoreBusy) "Scheduling…" else if (scopeChoice == "FULL_ACCOUNT") "Schedule 30-Day Deletion" else "Delete Data",
                        color = if (scopeChoice == "FULL_ACCOUNT") TrustDropColors.Error else MaterialTheme.colorScheme.primary,
                    )
                }
            }
        },
        dismissButton = {
            if (submittedResult == null) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MyQrSheet(
    store: TrustDropStore,
    onDismiss: () -> Unit,
    initialTab: Int = 0,
) {
    val clipboard = LocalClipboardManager.current
    var tabIndex by remember(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 1)) }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 36.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = if (tabIndex == 0) "My TrustDrop QR" else "Scan TrustDrop QR",
                style = MaterialTheme.typography.headlineMedium,
            )
            Spacer(Modifier.height(12.dp))
            PillSegmentedControl(
                options = listOf("My QR", "Scan QR"),
                selectedIndex = tabIndex,
                onSelect = { tabIndex = it },
            )
            Spacer(Modifier.height(18.dp))

            AnimatedContent(
                targetState = tabIndex,
                transitionSpec = {
                    fadeIn(tween(180)) togetherWith fadeOut(tween(140))
                },
                label = "myQrSheetTab",
            ) { mode ->
                if (mode == 0) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(
                            store.userProfile.username,
                            style = MaterialTheme.typography.titleMedium,
                            color = if (LocalIsDarkTheme.current) TrustDropColors.AccentSoft else TrustDropColors.Accent,
                        )
                        Spacer(Modifier.height(14.dp))
                        QrCode(
                            content = "trustdrop://connect/${store.userProfile.userId}?u=${store.userProfile.username}",
                            size = 204.dp,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "Invite Code: ${store.userProfile.inviteCode}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(16.dp))
                        PrimaryCapsuleButton(
                            label = "Copy Invite Code",
                            containerColor = TrustDropColors.Accent,
                            contentColor = Color.White,
                            onClick = {
                                clipboard.setText(AnnotatedString(store.userProfile.inviteCode))
                                store.showMessage("Invite code copied")
                                onDismiss()
                            },
                        )
                        Spacer(Modifier.height(10.dp))
                        SecondaryCapsuleButton(
                            label = "Switch to Scan QR",
                            onClick = { tabIndex = 1 },
                            leading = {
                                Icon(
                                    Icons.Rounded.QrCodeScanner,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                        )
                    }
                } else {
                    QrScannerPanel(
                        onPayloadDetected = { payload ->
                            store.handleScannedQrPayload(payload)
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun RecoveryKeyBackupDialog(
    store: TrustDropStore,
    onDismiss: () -> Unit,
) {
    val clipboard = LocalClipboardManager.current
    val keyText = store.currentRecoveryKey
    val qrText = store.recoveryKeyQrPayload ?: keyText?.let {
        "trustdrop://recover?username=${store.userProfile.username}&key=$it"
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Recovery Key & Backup QR") },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "Save this key or QR outside this phone. After an uninstall, use Restore Existing Account to get back ${store.userProfile.username}.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(14.dp))
                if (!keyText.isNullOrBlank() && !qrText.isNullOrBlank()) {
                    QrCode(content = qrText, size = 168.dp)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = keyText,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.W800,
                        fontSize = 13.sp,
                        color = if (LocalIsDarkTheme.current) TrustDropColors.AccentSoft else TrustDropColors.Accent,
                    )
                } else {
                    Text(
                        text = "For security, old recovery keys are stored only as one-way hashes on the server. Tap Generate New Key below to reveal & save a fresh backup key.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            if (!keyText.isNullOrBlank()) {
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(keyText))
                        store.showMessage("Recovery key copied")
                    },
                ) { Text("Copy Key") }
            } else {
                TextButton(
                    enabled = !store.restoreBusy,
                    onClick = { store.rotateRecoveryKey() },
                ) { Text(if (store.restoreBusy) "Generating…" else "Generate New Key") }
            }
        },
        dismissButton = {
            Row {
                if (!keyText.isNullOrBlank()) {
                    TextButton(
                        enabled = !store.restoreBusy,
                        onClick = { store.rotateRecoveryKey() },
                    ) { Text("Rotate") }
                }
                TextButton(onClick = onDismiss) { Text("Done") }
            }
        },
    )
}

@Composable
private fun ApproveDeviceLinkDialog(
    store: TrustDropStore,
    onDismiss: () -> Unit,
) {
    var codeInput by remember { mutableStateOf("") }
    var useScanner by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Approve Linked Device") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = "On your reinstalled phone or TV, choose Restore Account → Other Device, then enter its 6-digit code or scan its QR.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(12.dp))
                if (!useScanner) {
                    OutlinedTextField(
                        value = codeInput,
                        onValueChange = { codeInput = it.filter { c -> c.isDigit() || c == ' ' || c == '-' }.take(8) },
                        label = { Text("6-Digit Link Code") },
                        placeholder = { Text("482 917") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    TextButton(onClick = { useScanner = true }) {
                        Icon(Icons.Rounded.QrCodeScanner, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Scan QR Instead")
                    }
                } else {
                    QrScannerPanel(
                        onPayloadDetected = { payload ->
                            useScanner = false
                            store.approveOtherDevice(payload, onSuccess = onDismiss)
                        },
                    )
                    TextButton(onClick = { useScanner = false }) { Text("Enter 6-Digit Code Instead") }
                }
            }
        },
        confirmButton = {
            if (!useScanner) {
                TextButton(
                    enabled = codeInput.filter { it.isDigit() }.length == 6,
                    onClick = {
                        store.approveOtherDevice(codeInput) { onDismiss() }
                    },
                ) { Text("Approve Device") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}
