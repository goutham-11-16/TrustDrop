package com.trustdrop.app.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trustdrop.app.data.ContactStatus
import com.trustdrop.app.data.DeviceType
import com.trustdrop.app.data.TransferDirection
import com.trustdrop.app.data.TransferState
import com.trustdrop.app.data.TrustedContact
import com.trustdrop.app.data.UserDevice
import com.trustdrop.app.state.TrustDropStore
import com.trustdrop.app.ui.components.AvatarCircle
import com.trustdrop.app.ui.components.CARD_RADIUS
import com.trustdrop.app.ui.components.GroupedCard
import com.trustdrop.app.ui.components.GroupedDivider
import com.trustdrop.app.ui.components.LargePageHeader
import com.trustdrop.app.ui.components.PAGE_GUTTER
import com.trustdrop.app.ui.components.SearchField
import com.trustdrop.app.ui.components.SectionHeader
import com.trustdrop.app.ui.components.ShimmerHorizontalTiles
import com.trustdrop.app.ui.components.ShimmerSkeletonCard
import com.trustdrop.app.ui.components.StatusBadgePill
import com.trustdrop.app.ui.components.TrustDropPullToRefresh
import com.trustdrop.app.ui.components.bouncyPress
import com.trustdrop.app.ui.components.frostedGlassCard
import com.trustdrop.app.ui.components.liquidGlass
import com.trustdrop.app.ui.theme.LocalIsDarkTheme
import com.trustdrop.app.ui.theme.TrustDropColors

@Composable
fun HomeScreen(
    store: TrustDropStore,
    contentPadding: PaddingValues,
    onOpenContact: (String) -> Unit,
    onSendToContact: (String) -> Unit,
    onSendToMyDevice: (UserDevice) -> Unit,
    onOpenAddContact: () -> Unit,
    onOpenScanQr: () -> Unit,
    onOpenTransfers: () -> Unit,
    onOpenDevicesTab: () -> Unit,
    onOpenDevices: () -> Unit,
    onOpenQuickTransfer: (Int?) -> Unit = {},
    onOpenHistoryDetails: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    val acceptedContacts = store.contacts.filter { it.status == ContactStatus.ACCEPTED }
    val filteredContacts = if (query.isBlank()) acceptedContacts else {
        acceptedContacts.filter {
            it.effectiveName.contains(query, ignoreCase = true) ||
                it.username.contains(query, ignoreCase = true)
        }
    }
    val onlineContacts = filteredContacts.filter { it.isOnline }
    val favouriteContacts = filteredContacts.filter { it.isFavourite }
    val pendingIncoming = store.contacts.filter { it.status == ContactStatus.PENDING_INCOMING }
    val myOnlineDevices = store.myDevices.filter { !it.isRevoked && !it.isCurrentDevice }

    TrustDropPullToRefresh(
        isRefreshing = store.isRefreshing,
        onRefresh = { store.manualRefresh() },
        topPadding = contentPadding.calculateTopPadding(),
        modifier = modifier,
    ) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        item {
            val activeDeviceCount = store.myDevices.count { !it.isRevoked }
            LargePageHeader(
                title = "Home",
                subtitle = "${store.userProfile.username} · $activeDeviceCount registered ${if (activeDeviceCount == 1) "device" else "devices"}",
                showWordmark = true,
            )
        }

        item {
            Spacer(Modifier.height(10.dp))
            Box(Modifier.padding(horizontal = PAGE_GUTTER)) {
                SearchField(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = "Search devices or @handle",
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        item {
            Spacer(Modifier.height(16.dp))
            val isDark = LocalIsDarkTheme.current
            val quickAccent = if (isDark) TrustDropColors.AccentSoft else TrustDropColors.Accent
            GroupedCard(
                accentGlow = TrustDropColors.Accent,
                onClick = { onOpenQuickTransfer(null) },
            ) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(TrustDropColors.Accent.copy(alpha = if (isDark) 0.22f else 0.12f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Bolt,
                                contentDescription = null,
                                tint = quickAccent,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                text = "Quick Transfer",
                                style = MaterialTheme.typography.titleMedium,
                                fontSize = 16.sp,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = "Instant QR send & receive without adding contacts",
                                style = MaterialTheme.typography.bodyMedium,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .bouncyPress { onOpenQuickTransfer(0) }
                                .clip(CircleShape)
                                .background(TrustDropColors.Accent),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.AutoMirrored.Rounded.Send,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "Send",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                            )
                        }
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp)
                                .bouncyPress { onOpenQuickTransfer(1) }
                                .clip(CircleShape)
                                .background(if (isDark) MaterialTheme.colorScheme.surfaceContainerHigh else Color(0xFFE8EDF6)),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Rounded.QrCode2,
                                contentDescription = null,
                                tint = quickAccent,
                                modifier = Modifier.size(17.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                "Receive",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }
            }
        }

        if (pendingIncoming.isNotEmpty()) {
            item {
                Spacer(Modifier.height(16.dp))
                GroupedCard {
                    pendingIncoming.forEachIndexed { idx, req ->
                        if (idx > 0) GroupedDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AvatarCircle(initials = req.initials, size = 42.dp, isOnline = req.isOnline)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = "${req.displayName} wants to connect",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontSize = 15.sp,
                                )
                                Text(
                                    text = req.username,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(TrustDropColors.Accent)
                                    .clickable { store.acceptFriendRequest(req.contactId) }
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                            ) {
                                Text("Accept", style = MaterialTheme.typography.labelMedium, color = Color.White)
                            }
                        }
                    }
                }
            }
        }

        if (store.activeTransfers.isNotEmpty()) {
            item {
                Spacer(Modifier.height(18.dp))
                SectionHeader(
                    title = "Active Transfers",
                    actionLabel = "View all",
                    onAction = onOpenTransfers,
                )
                val topTx = store.activeTransfers.first()
                val animatedProgress by animateFloatAsState(
                    targetValue = topTx.progress,
                    animationSpec = tween(650),
                    label = "homeTxProgress",
                )
                GroupedCard(accentGlow = TrustDropColors.Accent, onClick = onOpenTransfers) {
                    Column(Modifier.padding(16.dp).animateContentSize()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(TrustDropColors.Accent.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (topTx.direction == TransferDirection.SENDING) {
                                        Icons.Rounded.ArrowUpward
                                    } else {
                                        Icons.Rounded.ArrowDownward
                                    },
                                    contentDescription = null,
                                    tint = TrustDropColors.AccentSoft,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    text = topTx.fileName,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = "${topTx.peerName} · ${topTx.deviceName} · ETA ${topTx.etaLabel}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            StatusBadgePill(text = topTx.speedLabel, color = TrustDropColors.AccentSoft)
                        }
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(
                            progress = { animatedProgress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(CircleShape),
                            color = TrustDropColors.Accent,
                            trackColor = MaterialTheme.colorScheme.outline,
                        )
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(18.dp))
            SectionHeader(
                title = "Trusted Online",
                actionLabel = "Devices (${acceptedContacts.size})",
                onAction = onOpenDevicesTab,
            )
            if (store.isInitialLoading && store.contacts.isEmpty()) {
                ShimmerHorizontalTiles(count = 3)
            } else if (onlineContacts.isEmpty()) {
                GroupedCard(onClick = onOpenAddContact) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = if (acceptedContacts.isEmpty()) {
                                "No trusted contacts yet. Add a friend to send files."
                            } else {
                                "No matching contacts online right now."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(10.dp))
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(TrustDropColors.Accent)
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Text("Send Request", style = MaterialTheme.typography.labelMedium, color = Color.White)
                        }
                    }
                }
            } else {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = PAGE_GUTTER),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(onlineContacts, key = { it.contactId }) { contact ->
                        OnlineContactTile(
                            contact = contact,
                            onClick = { onSendToContact(contact.contactId) },
                            onInfoClick = { onOpenContact(contact.contactId) },
                        )
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(18.dp))
            SectionHeader(
                title = "My Other Devices",
                actionLabel = "Manage",
                onAction = onOpenDevices,
            )
            if (store.isInitialLoading && myOnlineDevices.isEmpty()) {
                ShimmerSkeletonCard(rowCount = 2)
            } else if (myOnlineDevices.isEmpty()) {
                GroupedCard {
                    Text(
                        text = "No other devices paired yet. Tap Manage to pair an Android TV or second device.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            } else {
                GroupedCard {
                    myOnlineDevices.forEachIndexed { idx, dev ->
                        if (idx > 0) GroupedDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSendToMyDevice(dev) }
                                .padding(horizontal = 14.dp, vertical = 13.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(11.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = when (dev.type) {
                                        DeviceType.PHONE -> Icons.Rounded.PhoneAndroid
                                        DeviceType.ANDROID_TV -> Icons.Rounded.Tv
                                        DeviceType.DESKTOP -> Icons.Rounded.Computer
                                    },
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onBackground,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(dev.name, style = MaterialTheme.typography.titleMedium, fontSize = 15.sp)
                                Text(
                                    if (dev.isShared) "Shared TV · ${dev.lastSeen}" else dev.lastSeen,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontSize = 12.sp,
                                    color = if (dev.isOnline) TrustDropColors.Online else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Drop", style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }
        }

        if (favouriteContacts.isNotEmpty()) {
            item {
                Spacer(Modifier.height(18.dp))
                SectionHeader(title = "Favourite People")
                GroupedCard {
                    favouriteContacts.forEachIndexed { idx, contact ->
                        if (idx > 0) GroupedDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenContact(contact.contactId) }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            AvatarCircle(
                                initials = contact.initials,
                                size = 42.dp,
                                isOnline = contact.isOnline,
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(contact.effectiveName, style = MaterialTheme.typography.titleMedium, fontSize = 15.sp)
                                    Spacer(Modifier.width(6.dp))
                                    Icon(
                                        Icons.Rounded.Star,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                                Text(
                                    "${contact.username} · ${contact.devices.size} devices",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            StatusBadgePill(
                                text = contact.permission.shortLabel,
                                color = TrustDropColors.AccentSoft,
                            )
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(18.dp))
            SectionHeader(
                title = "Recent Activity",
                actionLabel = "View all",
                onAction = onOpenTransfers,
            )
            if (store.isInitialLoading && store.transferHistory.isEmpty()) {
                ShimmerSkeletonCard(rowCount = 3)
            } else if (store.transferHistory.isEmpty()) {
                GroupedCard {
                    Text(
                        text = "No transfer history yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            } else {
                GroupedCard {
                    store.transferHistory.take(3).forEachIndexed { idx, item ->
                        if (idx > 0) GroupedDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenHistoryDetails(item.transferId) }
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Verified,
                                contentDescription = null,
                                tint = if (item.sha256Verified) TrustDropColors.TransferSuccess else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    item.fileName,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontSize = 14.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${item.peerName} (${item.deviceName}) · ${item.fileSizeLabel}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Text(
                                item.timestamp,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun OnlineContactTile(
    contact: TrustedContact,
    onClick: () -> Unit,
    onInfoClick: () -> Unit,
) {
    val shape = RoundedCornerShape(CARD_RADIUS)
    Column(
        modifier = Modifier
            .width(148.dp)
            .bouncyPress(onClick = onClick)
            .frostedGlassCard(shape = shape)
            .padding(14.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            AvatarCircle(
                initials = contact.initials,
                size = 44.dp,
                isOnline = contact.isOnline,
            )
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable(onClick = onInfoClick)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text("Info", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(
            text = contact.effectiveName,
            style = MaterialTheme.typography.titleMedium,
            fontSize = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = "${contact.devices.count { it.isOnline }} online device",
            style = MaterialTheme.typography.bodyMedium,
            fontSize = 12.sp,
            color = TrustDropColors.Online,
            maxLines = 1,
        )
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(CircleShape)
                .background(TrustDropColors.Accent)
                .padding(vertical = 7.dp),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
            Spacer(Modifier.width(5.dp))
            Text("Send File", style = MaterialTheme.typography.labelSmall, color = Color.White)
        }
    }
}
