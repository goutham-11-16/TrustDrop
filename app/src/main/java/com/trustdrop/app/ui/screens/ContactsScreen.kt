package com.trustdrop.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trustdrop.app.data.ContactStatus
import com.trustdrop.app.data.DeviceType
import com.trustdrop.app.data.TransferPermission
import com.trustdrop.app.data.TrustedContact
import com.trustdrop.app.data.UserDevice
import com.trustdrop.app.state.TrustDropStore
import com.trustdrop.app.ui.components.AvatarCircle
import com.trustdrop.app.ui.components.EmptyStateCard
import com.trustdrop.app.ui.components.GroupedCard
import com.trustdrop.app.ui.components.GroupedDivider
import com.trustdrop.app.ui.components.GroupedRow
import com.trustdrop.app.ui.components.LargePageHeader
import com.trustdrop.app.ui.components.PAGE_GUTTER
import com.trustdrop.app.ui.components.PillSegmentedControl
import com.trustdrop.app.ui.components.PrimaryCapsuleButton
import com.trustdrop.app.ui.components.QrCode
import com.trustdrop.app.ui.components.QrScannerPanel
import com.trustdrop.app.ui.components.RefreshIconButton
import com.trustdrop.app.ui.components.SearchField
import com.trustdrop.app.ui.components.SecondaryCapsuleButton
import com.trustdrop.app.ui.components.SectionHeader
import com.trustdrop.app.ui.components.ShimmerSkeletonCard
import com.trustdrop.app.ui.components.StatusBadgePill
import com.trustdrop.app.ui.components.TrustDropPullToRefresh
import com.trustdrop.app.ui.components.bouncyPress
import com.trustdrop.app.ui.components.frostedGlassCard
import com.trustdrop.app.ui.components.liquidGlass
import com.trustdrop.app.ui.theme.TrustDropColors

/**
 * Renamed to "Devices" per user feedback: combines the user's own registered
 * devices with trusted contacts and their verified endpoints.
 */
@Composable
fun ContactsScreen(
    store: TrustDropStore,
    contentPadding: PaddingValues,
    onOpenContact: (String) -> Unit,
    onOpenAddContact: () -> Unit,
    onOpenScanQr: () -> Unit,
    onOpenMyDevices: () -> Unit,
    onSendToMyDevice: (UserDevice) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    var filterIndex by remember { mutableIntStateOf(0) }
    val filters = listOf("All", "Online", "Pending", "Blocked")

    val filtered = store.contacts.filter { contact ->
        val matchesFilter = when (filterIndex) {
            1 -> contact.status == ContactStatus.ACCEPTED && contact.isOnline
            2 -> contact.status == ContactStatus.PENDING_INCOMING || contact.status == ContactStatus.PENDING_OUTGOING
            3 -> contact.status == ContactStatus.BLOCKED
            else -> contact.status != ContactStatus.BLOCKED
        }
        val matchesQuery = query.isBlank() ||
            contact.effectiveName.contains(query, ignoreCase = true) ||
            contact.username.contains(query, ignoreCase = true) ||
            contact.displayName.contains(query, ignoreCase = true) ||
            contact.devices.any { it.name.contains(query, ignoreCase = true) }
        matchesFilter && matchesQuery
    }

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
            LargePageHeader(
                title = "Devices",
                subtitle = "Your devices & trusted contact endpoints",
            )
        }

        item {
            Spacer(Modifier.height(10.dp))
            Row(
                modifier = Modifier.padding(horizontal = PAGE_GUTTER),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SearchField(
                    query = query,
                    onQueryChange = { query = it },
                    placeholder = "Search devices, names or @handle",
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                RefreshIconButton(
                    isRefreshing = store.isRefreshing,
                    onClick = { store.manualRefresh() },
                )
            }
        }

        if (filterIndex == 0 && query.isBlank()) {
            item {
                Spacer(Modifier.height(14.dp))
                SectionHeader(
                    title = "My Devices (${store.myDevices.count { !it.isRevoked }})",
                    actionLabel = "Manage",
                    onAction = onOpenMyDevices,
                )
                GroupedCard {
                    store.myDevices.filter { !it.isRevoked }.forEachIndexed { idx, dev ->
                        if (idx > 0) GroupedDivider()
                        GroupedRow(
                            icon = when (dev.type) {
                                DeviceType.PHONE -> Icons.Rounded.PhoneAndroid
                                DeviceType.ANDROID_TV -> Icons.Rounded.Tv
                                DeviceType.DESKTOP -> Icons.Rounded.Computer
                            },
                            title = dev.name,
                            subtitle = when {
                                dev.isCurrentDevice -> "This device · ${dev.lastSeen}"
                                dev.isShared -> "Shared TV · ${dev.lastSeen}"
                                else -> dev.lastSeen
                            },
                            value = if (dev.isCurrentDevice) "Active" else "Drop",
                            iconTint = if (dev.isOnline) TrustDropColors.Online else MaterialTheme.colorScheme.onSurfaceVariant,
                            onClick = {
                                if (dev.isCurrentDevice) onOpenMyDevices() else onSendToMyDevice(dev)
                            },
                        )
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(16.dp))
            SectionHeader(title = "Trusted People & Devices")
            PillSegmentedControl(
                options = filters,
                selectedIndex = filterIndex,
                onSelect = { filterIndex = it },
                modifier = Modifier.padding(horizontal = PAGE_GUTTER),
            )
            Spacer(Modifier.height(14.dp))
        }

        if (store.isInitialLoading && filtered.isEmpty()) {
            item {
                ShimmerSkeletonCard(rowCount = 3)
            }
        } else if (filtered.isEmpty()) {
            item {
                EmptyStateCard(
                    icon = Icons.Rounded.Devices,
                    title = "No devices in this view",
                    description = "Add trusted contacts via QR code, username search, or invite link.",
                )
            }
        } else {
            item {
                GroupedCard {
                    filtered.forEachIndexed { idx, contact ->
                        if (idx > 0) GroupedDivider()
                        ContactListRow(
                            contact = contact,
                            onClick = { onOpenContact(contact.contactId) },
                            onAccept = { store.acceptFriendRequest(contact.contactId) },
                            onReject = { store.rejectFriendRequest(contact.contactId) },
                        )
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun ContactListRow(
    contact: TrustedContact,
    onClick: () -> Unit,
    onAccept: () -> Unit,
    onReject: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AvatarCircle(
            initials = contact.initials,
            size = 46.dp,
            isOnline = if (contact.status == ContactStatus.ACCEPTED) contact.isOnline else null,
        )
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = contact.effectiveName,
                    style = MaterialTheme.typography.titleMedium,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (contact.nickname != null) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "(${contact.displayName})",
                        style = MaterialTheme.typography.bodyMedium,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
            }
            Text(
                text = "${contact.username} · ${contact.devices.size} device(s)",
                style = MaterialTheme.typography.bodyMedium,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        when (contact.status) {
            ContactStatus.PENDING_INCOMING -> {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .clickable(onClick = onReject)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text("Decline", style = MaterialTheme.typography.labelSmall)
                    }
                    Box(
                        modifier = Modifier
                            .clip(CircleShape)
                            .background(TrustDropColors.Accent)
                            .clickable(onClick = onAccept)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text("Accept", style = MaterialTheme.typography.labelSmall, color = Color.White)
                    }
                }
            }
            ContactStatus.PENDING_OUTGOING -> {
                StatusBadgePill("Pending", MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ContactStatus.BLOCKED -> {
                StatusBadgePill("Blocked", TrustDropColors.Error)
            }
            ContactStatus.ACCEPTED -> {
                val badgeColor = when (contact.permission) {
                    TransferPermission.ALWAYS_ACCEPT -> TrustDropColors.Online
                    TransferPermission.ASK_EVERY_TIME -> TrustDropColors.AccentSoft
                    TransferPermission.BLOCK -> TrustDropColors.Error
                }
                StatusBadgePill(contact.permission.shortLabel, badgeColor)
            }
        }
    }
}

@Composable
fun ContactDetailsScreen(
    store: TrustDropStore,
    contactId: String,
    contentPadding: PaddingValues,
    onSelectDeviceAndSend: (TrustedContact, UserDevice) -> Unit,
    onBack: () -> Unit,
) {
    val contact = store.contacts.firstOrNull { it.contactId == contactId }
    if (contact == null) {
        Box(Modifier.fillMaxSize().padding(contentPadding), contentAlignment = Alignment.Center) {
            Text("Contact not found", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    var showNicknameDialog by remember { mutableStateOf(false) }
    var nicknameInput by remember(contact.nickname) { mutableStateOf(contact.nickname.orEmpty()) }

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
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = PAGE_GUTTER, vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AvatarCircle(
                    initials = contact.initials,
                    size = 78.dp,
                    isOnline = contact.isOnline,
                )
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = contact.effectiveName,
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    IconButton(onClick = { store.toggleFavourite(contact.contactId) }) {
                        Icon(
                            imageVector = if (contact.isFavourite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                            contentDescription = "Favourite",
                            tint = if (contact.isFavourite) TrustDropColors.AccentSoft else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    text = "${contact.username} · ID ${contact.userId}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (contact.nickname != null) {
                    Text(
                        text = "Account name: ${contact.displayName}",
                        style = MaterialTheme.typography.labelMedium,
                        color = TrustDropColors.AccentSoft,
                    )
                }
            }
        }

        item {
            Spacer(Modifier.height(14.dp))
            SectionHeader(title = "Incoming Transfer Policy")
            Column(Modifier.padding(horizontal = PAGE_GUTTER)) {
                val options = TransferPermission.entries.map { it.shortLabel }
                PillSegmentedControl(
                    options = options,
                    selectedIndex = TransferPermission.entries.indexOf(contact.permission),
                    onSelect = { idx ->
                        store.updateContactPermission(contact.contactId, TransferPermission.entries[idx])
                    },
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "Private to you. Enforced even when sharing through a group.",
                    style = MaterialTheme.typography.bodyMedium,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        item {
            Spacer(Modifier.height(18.dp))
            SectionHeader(title = "Registered Devices (${contact.devices.size})")
            GroupedCard {
                contact.devices.forEachIndexed { idx, device ->
                    if (idx > 0) GroupedDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelectDeviceAndSend(contact, device) }
                            .padding(horizontal = 14.dp, vertical = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(RoundedCornerShape(10.dp))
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
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(device.name, style = MaterialTheme.typography.titleMedium, fontSize = 15.sp)
                            Text(
                                "${device.type.label} · ${device.lastSeen}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontSize = 12.sp,
                                color = if (device.isOnline) TrustDropColors.Online else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Box(
                            modifier = Modifier
                                .clip(CircleShape)
                                .background(TrustDropColors.Accent)
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, tint = Color.White, modifier = Modifier.size(13.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Send", style = MaterialTheme.typography.labelSmall, color = Color.White)
                            }
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(18.dp))
            SectionHeader(title = "Actions")
            GroupedCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { showNicknameDialog = true }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Edit, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Custom Private Nickname", style = MaterialTheme.typography.titleMedium, fontSize = 15.sp)
                        Text(
                            contact.nickname ?: "Not set (visible only to you)",
                            style = MaterialTheme.typography.bodyMedium,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                GroupedDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            val next = if (contact.status == ContactStatus.BLOCKED) {
                                TransferPermission.ASK_EVERY_TIME
                            } else {
                                TransferPermission.BLOCK
                            }
                            store.updateContactPermission(contact.contactId, next)
                        }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Block, contentDescription = null, tint = TrustDropColors.Warning, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(
                        if (contact.status == ContactStatus.BLOCKED) "Unblock Contact" else "Block Contact",
                        style = MaterialTheme.typography.titleMedium,
                        fontSize = 15.sp,
                        color = TrustDropColors.Warning,
                    )
                }
                GroupedDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            store.removeContact(contact.contactId)
                            onBack()
                        }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = TrustDropColors.Error, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "Remove Trusted Contact",
                        style = MaterialTheme.typography.titleMedium,
                        fontSize = 15.sp,
                        color = TrustDropColors.Error,
                    )
                }
            }
        }
    }
    }

    if (showNicknameDialog) {
        AlertDialog(
            onDismissRequest = { showNicknameDialog = false },
            title = { Text("Custom Nickname") },
            text = {
                OutlinedTextField(
                    value = nicknameInput,
                    onValueChange = { nicknameInput = it },
                    label = { Text("Private local name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        store.updateContactNickname(contact.contactId, nicknameInput)
                        showNicknameDialog = false
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showNicknameDialog = false }) { Text("Cancel") }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddContactSheet(
    store: TrustDropStore,
    onDismiss: () -> Unit,
) {
    var modeIndex by remember { mutableIntStateOf(0) }
    var searchInput by remember { mutableStateOf("") }
    var inviteInput by remember { mutableStateOf("") }
    val clipboard = LocalClipboardManager.current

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
        ) {
            Text("Add Trusted Device", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(14.dp))
            PillSegmentedControl(
                options = listOf("My QR", "Scan QR", "Search", "Code"),
                selectedIndex = modeIndex,
                onSelect = { modeIndex = it },
            )
            Spacer(Modifier.height(18.dp))

            when (modeIndex) {
                0 -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        QrCode(
                            content = "trustdrop://connect/${store.userProfile.userId}?u=${store.userProfile.username}&code=${store.userProfile.inviteCode}",
                            size = 196.dp,
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(store.userProfile.username, style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Invite Code: ${store.userProfile.inviteCode}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.height(14.dp))
                        SecondaryCapsuleButton(
                            label = "Copy Invite Link",
                            onClick = {
                                clipboard.setText(AnnotatedString("https://trustdrop.app/invite/${store.userProfile.inviteCode}"))
                                store.showMessage("Invite link copied")
                            },
                            leading = { Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp)) },
                        )
                    }
                }
                1 -> {
                    QrScannerPanel(
                        onPayloadDetected = { payload ->
                            store.handleScannedQrPayload(payload)
                            onDismiss()
                        },
                    )
                }
                2 -> {
                    SearchField(
                        query = searchInput,
                        onQueryChange = { searchInput = it },
                        placeholder = "Enter @username (e.g. @nova_9120)",
                    )
                    Spacer(Modifier.height(14.dp))
                    PrimaryCapsuleButton(
                        label = "Send Trust Request",
                        enabled = searchInput.trim().length >= 3,
                        containerColor = TrustDropColors.Accent,
                        contentColor = Color.White,
                        onClick = {
                            store.sendFriendRequest(searchInput)
                            onDismiss()
                        },
                    )
                }
                else -> {
                    OutlinedTextField(
                        value = inviteInput,
                        onValueChange = { inviteInput = it },
                        label = { Text("Invitation code or link") },
                        placeholder = { Text("TD-XXXX-XXX") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(14.dp))
                    PrimaryCapsuleButton(
                        label = "Connect with Code",
                        enabled = inviteInput.trim().length >= 4,
                        containerColor = TrustDropColors.Accent,
                        contentColor = Color.White,
                        onClick = {
                            store.handleScannedQrPayload(inviteInput)
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}

@Composable
fun DeviceSelectionScreen(
    store: TrustDropStore,
    contactId: String,
    contentPadding: PaddingValues,
    onContinueToSend: (contact: TrustedContact, selectedDevices: List<UserDevice>) -> Unit,
) {
    val contact = store.contacts.firstOrNull { it.contactId == contactId }
    if (contact == null) {
        Box(Modifier.fillMaxSize().padding(contentPadding), contentAlignment = Alignment.Center) {
            Text("Contact not found")
        }
        return
    }
    var selectedIds by remember {
        mutableStateOf(
            contact.devices.filter { it.isOnline }.map { it.deviceId }.ifEmpty {
                listOfNotNull(contact.devices.firstOrNull()?.deviceId)
            }.toSet(),
        )
    }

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
                title = "Select Devices",
                subtitle = "Choose receiving devices for ${contact.effectiveName}",
            )
            Spacer(Modifier.height(12.dp))
        }
        item {
            GroupedCard {
                contact.devices.forEachIndexed { idx, device ->
                    if (idx > 0) GroupedDivider()
                    val selected = device.deviceId in selectedIds
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selectedIds = if (selected) selectedIds - device.deviceId else selectedIds + device.deviceId
                            }
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = when (device.type) {
                                DeviceType.PHONE -> Icons.Rounded.PhoneAndroid
                                DeviceType.ANDROID_TV -> Icons.Rounded.Tv
                                DeviceType.DESKTOP -> Icons.Rounded.Computer
                            },
                            contentDescription = null,
                            modifier = Modifier.size(22.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(device.name, style = MaterialTheme.typography.titleMedium, fontSize = 15.sp)
                            Text(
                                "${device.type.label} · ${device.lastSeen}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontSize = 12.sp,
                                color = if (device.isOnline) TrustDropColors.Online else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = if (selected) TrustDropColors.AccentSoft else MaterialTheme.colorScheme.outline,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }
        item {
            Spacer(Modifier.height(20.dp))
            Box(Modifier.padding(horizontal = PAGE_GUTTER)) {
                PrimaryCapsuleButton(
                    label = "Continue (${selectedIds.size} selected)",
                    enabled = selectedIds.isNotEmpty(),
                    containerColor = TrustDropColors.Accent,
                    contentColor = Color.White,
                    onClick = {
                        val chosen = contact.devices.filter { it.deviceId in selectedIds }
                        onContinueToSend(contact, chosen)
                    },
                )
            }
        }
    }
    }
}
