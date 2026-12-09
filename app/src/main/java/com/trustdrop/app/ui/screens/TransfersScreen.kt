package com.trustdrop.app.ui.screens

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trustdrop.app.data.ActiveTransfer
import com.trustdrop.app.data.FileCategory
import com.trustdrop.app.data.IncomingTransferRequest
import com.trustdrop.app.data.PickedFileItem
import com.trustdrop.app.data.TransferDirection
import com.trustdrop.app.data.TransferHistoryItem
import com.trustdrop.app.data.TransferPath
import com.trustdrop.app.data.TransferState
import com.trustdrop.app.state.TrustDropStore
import com.trustdrop.app.ui.components.EmptyStateCard
import com.trustdrop.app.ui.components.GroupedCard
import com.trustdrop.app.ui.components.GroupedDivider
import com.trustdrop.app.ui.components.LargePageHeader
import com.trustdrop.app.ui.components.PAGE_GUTTER
import com.trustdrop.app.ui.components.PillSegmentedControl
import com.trustdrop.app.ui.components.PrimaryCapsuleButton
import com.trustdrop.app.ui.components.SecondaryCapsuleButton
import com.trustdrop.app.ui.components.SectionHeader
import com.trustdrop.app.ui.components.ShimmerSkeletonCard
import com.trustdrop.app.ui.components.StatusBadgePill
import com.trustdrop.app.ui.components.TrustDropPullToRefresh
import com.trustdrop.app.ui.components.bouncyPress
import com.trustdrop.app.ui.components.frostedGlassCard
import com.trustdrop.app.ui.theme.TrustDropColors
import kotlin.random.Random

@Composable
fun TransfersScreen(
    store: TrustDropStore,
    contentPadding: PaddingValues,
    onOpenSendFile: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var tabIndex by remember { mutableIntStateOf(0) }
    var historyDirectionFilter by remember { mutableIntStateOf(0) }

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
                title = "Transfers",
                subtitle = "${store.activeTransfers.size} active · ${store.transferHistory.size} history records",
            )
            Spacer(Modifier.height(10.dp))
            Box(Modifier.padding(horizontal = PAGE_GUTTER)) {
                PrimaryCapsuleButton(
                    label = "Send Files",
                    containerColor = TrustDropColors.Accent,
                    contentColor = Color.White,
                    onClick = onOpenSendFile,
                    leading = { Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp)) },
                )
            }
            Spacer(Modifier.height(14.dp))
            PillSegmentedControl(
                options = listOf("Active (${store.activeTransfers.size})", "History (${store.transferHistory.size})"),
                selectedIndex = tabIndex,
                onSelect = { tabIndex = it },
                modifier = Modifier.padding(horizontal = PAGE_GUTTER),
            )
            Spacer(Modifier.height(14.dp))
        }

        if (tabIndex == 0) {
            if (store.activeTransfers.isEmpty()) {
                item {
                    EmptyStateCard(
                        icon = Icons.Rounded.SwapVert,
                        title = "No active transfers",
                        description = "Tap Send Files above to pick real files and send to a trusted contact or device.",
                    )
                }
            } else {
                item {
                    GroupedCard(accentGlow = TrustDropColors.Accent) {
                        Column(Modifier.animateContentSize()) {
                            store.activeTransfers.forEachIndexed { idx, tx ->
                                if (idx > 0) GroupedDivider()
                                ActiveTransferRow(
                                    transfer = tx,
                                    onTogglePause = { store.togglePauseTransfer(tx.transferId) },
                                    onCancel = { store.cancelTransfer(tx.transferId) },
                                )
                            }
                        }
                    }
                }
            }
        } else {
            item {
                PillSegmentedControl(
                    options = listOf("All", "Sent", "Received"),
                    selectedIndex = historyDirectionFilter,
                    onSelect = { historyDirectionFilter = it },
                    modifier = Modifier.padding(horizontal = PAGE_GUTTER),
                )
                Spacer(Modifier.height(12.dp))
            }
            val filteredHistory = store.transferHistory.filter { item ->
                when (historyDirectionFilter) {
                    1 -> item.direction == TransferDirection.SENDING
                    2 -> item.direction == TransferDirection.RECEIVING
                    else -> true
                }
            }
            if (store.isInitialLoading && filteredHistory.isEmpty()) {
                item {
                    ShimmerSkeletonCard(rowCount = 3)
                }
            } else if (filteredHistory.isEmpty()) {
                item {
                    EmptyStateCard(
                        icon = Icons.Rounded.History,
                        title = "No matching history",
                        description = "Completed, verified, and cancelled transfers appear here.",
                    )
                }
            } else {
                item {
                    GroupedCard {
                        filteredHistory.forEachIndexed { idx, item ->
                            if (idx > 0) GroupedDivider()
                            HistoryRow(
                                item = item,
                                onClick = { store.openHistoryFile(item) },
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
private fun ActiveTransferRow(
    transfer: ActiveTransfer,
    onTogglePause: () -> Unit,
    onCancel: () -> Unit,
) {
    val animatedProgress by animateFloatAsState(
        targetValue = transfer.progress,
        animationSpec = tween(650),
        label = "txProgress",
    )
    val isPaused = transfer.state == TransferState.PAUSED
    val isVerifying = transfer.state == TransferState.VERIFYING

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(TrustDropColors.Accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = if (transfer.direction == TransferDirection.SENDING) {
                        Icons.Rounded.ArrowUpward
                    } else {
                        Icons.Rounded.ArrowDownward
                    },
                    contentDescription = null,
                    tint = TrustDropColors.AccentSoft,
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = transfer.fileName,
                    style = MaterialTheme.typography.titleMedium,
                    fontSize = 15.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "${if (transfer.direction == TransferDirection.SENDING) "To" else "From"} ${transfer.peerName} · ${transfer.deviceName}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                )
            }
            StatusBadgePill(
                text = transfer.path.label,
                color = if (transfer.path == TransferPath.LAN_DIRECT) TrustDropColors.Online else TrustDropColors.AccentSoft,
            )
        }

        Spacer(Modifier.height(12.dp))
        LinearProgressIndicator(
            progress = { animatedProgress },
            modifier = Modifier
                .fillMaxWidth()
                .height(7.dp)
                .clip(CircleShape),
            color = when {
                isVerifying -> TrustDropColors.TransferSuccess
                isPaused -> TrustDropColors.Warning
                else -> TrustDropColors.Accent
            },
            trackColor = MaterialTheme.colorScheme.outline,
        )

        Spacer(Modifier.height(12.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.65f))
                .padding(horizontal = 12.dp, vertical = 9.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TransferStat(
                label = "Progress",
                value = "${(transfer.progress * 100).toInt()}% · ${formatBytes(transfer.transferredBytes)} / ${transfer.fileSizeLabel}",
            )
            TransferStat(
                label = "Speed",
                value = transfer.speedLabel,
            )
            TransferStat(
                label = "ETA",
                value = transfer.etaLabel,
                valueColor = if (isPaused) TrustDropColors.Warning else MaterialTheme.colorScheme.onBackground,
            )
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
                    .bouncyPress(enabled = !isVerifying, onClick = onTogglePause)
                    .clip(CircleShape)
                    .background(
                        if (isPaused) TrustDropColors.Accent else MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                    contentDescription = null,
                    tint = if (isPaused) Color.White else MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (isPaused) "Resume" else "Pause",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.W700,
                    color = if (isPaused) Color.White else MaterialTheme.colorScheme.onBackground,
                )
            }

            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(40.dp)
                    .bouncyPress(onClick = onCancel)
                    .clip(CircleShape)
                    .background(TrustDropColors.Error.copy(alpha = 0.14f)),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = null,
                    tint = TrustDropColors.Error,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Cancel",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.W700,
                    color = TrustDropColors.Error,
                )
            }
        }
    }
}

@Composable
private fun TransferStat(
    label: String,
    value: String,
    valueColor: Color = MaterialTheme.colorScheme.onBackground,
) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.W700,
            color = valueColor,
        )
    }
}

@Composable
private fun HistoryRow(
    item: TransferHistoryItem,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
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
                imageVector = if (item.direction == TransferDirection.SENDING) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                contentDescription = null,
                tint = if (item.state == TransferState.COMPLETED) TrustDropColors.TransferSuccess else TrustDropColors.Error,
                modifier = Modifier.size(18.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(item.fileName, style = MaterialTheme.typography.titleMedium, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                "${item.peerName} (${item.deviceName}) · ${item.fileSizeLabel} · ${item.path.label}",
                style = MaterialTheme.typography.bodyMedium,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            if (item.sha256Verified) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Verified, contentDescription = null, tint = TrustDropColors.TransferSuccess, modifier = Modifier.size(13.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("SHA-256", style = MaterialTheme.typography.labelSmall, color = TrustDropColors.TransferSuccess)
                    Spacer(Modifier.width(5.dp))
                    Icon(
                        Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = "Open file",
                        tint = TrustDropColors.AccentSoft,
                        modifier = Modifier.size(13.dp),
                    )
                }
            } else {
                StatusBadgePill(item.state.label, TrustDropColors.Error)
            }
            Text(item.timestamp, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun SendFileScreen(
    store: TrustDropStore,
    initialRecipientName: String,
    initialRecipientUsername: String,
    initialDeviceName: String,
    contentPadding: PaddingValues,
    onBackAfterSend: () -> Unit,
) {
    val context = LocalContext.current
    var categoryIndex by remember { mutableIntStateOf(0) }
    var availableFiles by remember { mutableStateOf(emptyList<PickedFileItem>()) }
    var selectedFileIds by remember { mutableStateOf(emptySet<String>()) }
    var selectedPath by remember {
        mutableStateOf(
            if (store.settings.preferLanDirect) TransferPath.LAN_DIRECT else TransferPath.WEBRTC_P2P,
        )
    }

    val openDocsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            val picked = uris.mapIndexed { idx, uri ->
                runCatching {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val cursor = context.contentResolver.query(uri, null, null, null, null)
                var name = "Selected_File_${idx + 1}"
                var size = 1_200_000L
                cursor?.use { c ->
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (c.moveToFirst()) {
                        if (nameIdx >= 0) name = c.getString(nameIdx) ?: name
                        if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                    }
                }
                val ext = name.substringAfterLast('.', "FILE").uppercase()
                val category = when (ext) {
                    "JPG", "JPEG", "PNG", "WEBP" -> FileCategory.IMAGE
                    "MP4", "MKV", "MOV" -> FileCategory.VIDEO
                    "PDF", "DOC", "DOCX", "TXT" -> FileCategory.DOCUMENT
                    else -> FileCategory.ARCHIVE
                }
                PickedFileItem(
                    id = "picked_${Random.nextInt(1000, 9999)}_$idx",
                    name = name,
                    sizeBytes = size.coerceAtLeast(1024L),
                    sizeLabel = formatBytes(size.coerceAtLeast(1024L)),
                    category = category,
                    mimeLabel = ext,
                    contentUri = uri.toString(),
                )
            }
            availableFiles = picked + availableFiles
            selectedFileIds = selectedFileIds + picked.map { it.id }
        }
    }

    val categories = FileCategory.entries
    val activeCategory = categories[categoryIndex]
    val shownFiles = if (activeCategory == FileCategory.ALL) availableFiles else {
        availableFiles.filter { it.category == activeCategory }
    }
    val chosenFiles = availableFiles.filter { it.id in selectedFileIds }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        item {
            LargePageHeader(
                title = "Send Files",
                subtitle = "Recipient: $initialRecipientName ($initialDeviceName)",
            )
            Spacer(Modifier.height(12.dp))
            Box(Modifier.padding(horizontal = PAGE_GUTTER)) {
                val heroShape = RoundedCornerShape(22.dp)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = if (availableFiles.isEmpty()) 144.dp else 104.dp)
                        .bouncyPress(onClick = { openDocsLauncher.launch(arrayOf("*/*")) })
                        .frostedGlassCard(shape = heroShape, accentGlow = TrustDropColors.Accent)
                        .border(1.2.dp, TrustDropColors.AccentSoft.copy(alpha = 0.45f), heroShape)
                        .padding(horizontal = 20.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .clip(CircleShape)
                            .background(TrustDropColors.Accent.copy(alpha = 0.22f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FolderOpen,
                            contentDescription = null,
                            tint = TrustDropColors.AccentSoft,
                            modifier = Modifier.size(28.dp),
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = if (availableFiles.isEmpty()) "Pick Files from Device Storage" else "Add More Files from Device Storage",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.W700,
                        fontSize = 17.sp,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Browse photos, videos, PDFs, APKs, or any folder",
                        style = MaterialTheme.typography.bodyMedium,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
            PillSegmentedControl(
                options = categories.map { it.label },
                selectedIndex = categoryIndex,
                onSelect = { categoryIndex = it },
                modifier = Modifier.padding(horizontal = PAGE_GUTTER),
            )
        }

        item {
            Spacer(Modifier.height(14.dp))
            SectionHeader(title = "Selected Files")
            if (shownFiles.isEmpty()) {
                GroupedCard {
                    Text(
                        text = "No files selected yet. Tap Pick Files from Device Storage above.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            } else {
                GroupedCard {
                    shownFiles.forEachIndexed { idx, file ->
                    if (idx > 0) GroupedDivider()
                    val selected = file.id in selectedFileIds
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selectedFileIds = if (selected) selectedFileIds - file.id else selectedFileIds + file.id
                            }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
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
                                imageVector = when (file.category) {
                                    FileCategory.IMAGE -> Icons.Rounded.Image
                                    FileCategory.VIDEO -> Icons.Rounded.VideoFile
                                    FileCategory.DOCUMENT -> Icons.Rounded.Description
                                    else -> Icons.Rounded.Archive
                                },
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(file.name, style = MaterialTheme.typography.titleMedium, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${file.mimeLabel} · ${file.sizeLabel}", style = MaterialTheme.typography.bodyMedium, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(
                            Icons.Rounded.CheckCircle,
                            contentDescription = null,
                            tint = if (selected) TrustDropColors.AccentSoft else MaterialTheme.colorScheme.outline,
                        )
                    }
                }
            }
            }
        }

        item {
            Spacer(Modifier.height(16.dp))
            SectionHeader(title = "Connection Path")
            PillSegmentedControl(
                options = TransferPath.entries.map { it.label },
                selectedIndex = TransferPath.entries.indexOf(selectedPath),
                onSelect = { selectedPath = TransferPath.entries[it] },
                modifier = Modifier.padding(horizontal = PAGE_GUTTER),
            )
            Spacer(Modifier.height(18.dp))
            Box(Modifier.padding(horizontal = PAGE_GUTTER)) {
                PrimaryCapsuleButton(
                    label = "Send ${chosenFiles.size} File(s)",
                    enabled = chosenFiles.isNotEmpty(),
                    containerColor = TrustDropColors.Accent,
                    contentColor = Color.White,
                    onClick = {
                        store.startSendTransfer(
                            files = chosenFiles,
                            recipientName = initialRecipientName,
                            recipientUsername = initialRecipientUsername,
                            deviceName = initialDeviceName,
                            path = selectedPath,
                        )
                        onBackAfterSend()
                    },
                    leading = { Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp)) },
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IncomingTransferSheet(
    request: IncomingTransferRequest,
    onAccept: () -> Unit,
    onReject: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onReject,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                StatusBadgePill("Incoming File Request", TrustDropColors.AccentSoft)
                Spacer(Modifier.width(8.dp))
                StatusBadgePill(request.path.label, TrustDropColors.Online)
            }
            Spacer(Modifier.height(12.dp))
            Text(request.fileName, style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                "From ${request.senderName} (${request.senderUsername}) · ${request.senderDeviceName}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(0.5.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
                    .padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column {
                    Text("Type", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(request.fileTypeLabel, style = MaterialTheme.typography.titleMedium, fontSize = 14.sp)
                }
                Column {
                    Text("Size", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(request.fileSizeLabel, style = MaterialTheme.typography.titleMedium, fontSize = 14.sp)
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text("Expected SHA-256", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(request.sha256Expected.take(12) + "…", style = MaterialTheme.typography.labelMedium, color = TrustDropColors.AccentSoft)
                }
            }
            Spacer(Modifier.height(18.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.weight(1f)) {
                    SecondaryCapsuleButton(label = "Decline", onClick = onReject)
                }
                Box(Modifier.weight(1f)) {
                    PrimaryCapsuleButton(
                        label = "Accept",
                        containerColor = TrustDropColors.Accent,
                        contentColor = Color.White,
                        onClick = onAccept,
                    )
                }
            }
        }
    }
}

private fun formatBytes(bytes: Long): String {
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    return when {
        mb >= 1.0 -> String.format("%.1f MB", mb)
        kb >= 1.0 -> String.format("%.0f KB", kb)
        else -> "$bytes B"
    }
}
