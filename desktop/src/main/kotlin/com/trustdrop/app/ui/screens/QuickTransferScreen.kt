package com.trustdrop.app.ui.screens

import com.trustdrop.app.platform.DesktopFilePicker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trustdrop.app.data.FileCategory
import com.trustdrop.app.data.PickedFileItem
import com.trustdrop.app.state.TrustDropStore
import com.trustdrop.app.ui.components.GroupedCard
import com.trustdrop.app.ui.components.GroupedDivider
import com.trustdrop.app.ui.components.LargePageHeader
import com.trustdrop.app.ui.components.PAGE_GUTTER
import com.trustdrop.app.ui.components.PrimaryCapsuleButton
import com.trustdrop.app.ui.components.QrCode
import com.trustdrop.app.ui.components.QrScannerPanel
import com.trustdrop.app.ui.components.SecondaryCapsuleButton
import com.trustdrop.app.ui.components.SectionHeader
import com.trustdrop.app.ui.components.StatusBadgePill
import com.trustdrop.app.ui.components.bouncyPress
import com.trustdrop.app.ui.theme.TrustDropColors

@Composable
fun QuickTransferScreen(
    store: TrustDropStore,
    initialMode: Int?, // null = chooser, 0 = Send, 1 = Receive
    contentPadding: PaddingValues,
    onTransferStarted: () -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var mode by remember(initialMode) { mutableStateOf(initialMode) }
    var files by remember(store.pendingSharedFiles) { mutableStateOf(store.pendingSharedFiles) }
    var autoLaunchedPicker by remember { mutableStateOf(false) }
    var isStartingSend by remember { mutableStateOf(false) }
    var sendError by remember { mutableStateOf<String?>(null) }
    var isPickerOpen by remember { mutableStateOf(false) }
    val uiScope = rememberCoroutineScope()

    // Pressing Back inside a sub-mode goes back to the Quick Transfer Send/Receive chooser
    // when entered from the Home menu; when opened directly from an external Share Intent,
    // Back returns cleanly via onBack().


    val launchFilePicker: () -> Unit = {
        if (!isPickerOpen) {
            isPickerOpen = true
            uiScope.launch {
                try {
                    val pickedFiles = withContext(Dispatchers.IO) {
                        DesktopFilePicker.pickMultipleFiles("Select Files for Quick Drop")
                    }
                    if (pickedFiles.isNotEmpty()) {
                        val picked = withContext(Dispatchers.IO) {
                            store.pickFilesFromPaths(pickedFiles)
                        }
                        if (picked.isNotEmpty()) {
                            files = picked + files
                            sendError = null
                        }
                    }
                } finally {
                    isPickerOpen = false
                }
            }
        }
    }

    LaunchedEffect(mode) {
        when (mode) {
            1 -> store.generateQuickDropSession()
            0 -> {
                if (files.isEmpty() && !autoLaunchedPicker) {
                    autoLaunchedPicker = true
                    launchFilePicker()
                }
            }
        }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        item {
            val subtitle = when (mode) {
                0 -> if (files.isEmpty()) {
                    "Pick files first, then scan the receiver QR"
                } else {
                    "Point camera at receiver's Quick Transfer QR to drop immediately"
                }
                1 -> "Let any nearby sender scan this one-time QR — no pairing needed"
                else -> "Instant one-time QR transfer without adding contacts"
            }
            LargePageHeader(
                title = when (mode) {
                    0 -> "Quick Send"
                    1 -> "Quick Receive"
                    else -> "Quick Transfer"
                },
                subtitle = subtitle,
            )
            Spacer(Modifier.height(14.dp))
        }

        item {
            AnimatedContent(
                targetState = mode,
                label = "quickTransferMode",
            ) { currentMode ->
                when (currentMode) {
                    null -> Column(
                        modifier = Modifier.padding(horizontal = PAGE_GUTTER),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        GroupedCard(
                            accentGlow = TrustDropColors.Accent,
                            onClick = {
                                autoLaunchedPicker = false
                                sendError = null
                                mode = 0
                            },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(18.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(TrustDropColors.Accent.copy(alpha = 0.2f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.AutoMirrored.Rounded.Send,
                                        contentDescription = null,
                                        tint = TrustDropColors.AccentSoft,
                                        modifier = Modifier.size(24.dp),
                                    )
                                }
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "Send",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.W700,
                                        fontSize = 17.sp,
                                    )
                                    Text(
                                        "Pick files & open camera to scan receiver's QR",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                StatusBadgePill("Scan QR", TrustDropColors.AccentSoft)
                            }
                        }

                        GroupedCard(
                            accentGlow = TrustDropColors.Online,
                            onClick = { mode = 1 },
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(18.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(TrustDropColors.Online.copy(alpha = 0.18f)),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        Icons.Rounded.QrCode2,
                                        contentDescription = null,
                                        tint = TrustDropColors.Online,
                                        modifier = Modifier.size(26.dp),
                                    )
                                }
                                Spacer(Modifier.width(14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        "Receive",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.W700,
                                        fontSize = 17.sp,
                                    )
                                    Text(
                                        "Show a one-time QR code & auto-accept files instantly",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                StatusBadgePill("Show QR", TrustDropColors.Online)
                            }
                        }
                    }

                    1 -> Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val session = store.quickDropSession
                        GroupedCard(accentGlow = TrustDropColors.Online) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                StatusBadgePill(
                                    text = if (store.wsConnected) "Ready to receive instantly" else "Connecting live channel…",
                                    color = if (store.wsConnected) TrustDropColors.Online else TrustDropColors.Warning,
                                )
                                Spacer(Modifier.height(16.dp))
                                if (store.quickDropBusy && session == null) {
                                    Box(
                                        modifier = Modifier.size(220.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator(color = TrustDropColors.AccentSoft)
                                    }
                                } else if (session != null) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(22.dp))
                                            .background(Color.White)
                                            .padding(14.dp),
                                    ) {
                                        QrCode(
                                            content = session.qrPayload,
                                            size = 220.dp,
                                        )
                                    }
                                    Spacer(Modifier.height(14.dp))
                                    Text(
                                        text = "${session.displayName} · ${session.deviceName}",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.W700,
                                    )
                                    Text(
                                        text = "Files sent to this QR start transferring immediately (valid 10 min)",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                } else {
                                    Text(
                                        text = store.quickDropError ?: "Could not create Quick Receive QR.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = TrustDropColors.Error,
                                    )
                                }
                                Spacer(Modifier.height(16.dp))
                                SecondaryCapsuleButton(
                                    label = "Refresh QR",
                                    onClick = { store.generateQuickDropSession() },
                                    leading = {
                                        Icon(
                                            Icons.Rounded.Refresh,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                        )
                                    },
                                )
                            }
                        }

                        if (store.activeTransfers.isNotEmpty()) {
                            Spacer(Modifier.height(16.dp))
                            SectionHeader(title = "Receiving Now")
                            GroupedCard(accentGlow = TrustDropColors.Accent) {
                                Column(Modifier.padding(16.dp).animateContentSize()) {
                                    store.activeTransfers.forEachIndexed { idx, tx ->
                                        if (idx > 0) GroupedDivider()
                                        Text(
                                            "${tx.fileName} · ${(tx.progress * 100).toInt()}% (${tx.speedLabel})",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontSize = 14.sp,
                                            modifier = Modifier.padding(vertical = 4.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    else -> Column(Modifier.fillMaxWidth()) {
                        if (files.isEmpty()) {
                            Box(Modifier.padding(horizontal = PAGE_GUTTER)) {
                                val heroShape = RoundedCornerShape(22.dp)
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .bouncyPress(onClick = { launchFilePicker() })
                                        .clip(heroShape)
                                        .background(MaterialTheme.colorScheme.surfaceContainer)
                                        .border(1.2.dp, TrustDropColors.AccentSoft.copy(alpha = 0.45f), heroShape)
                                        .padding(24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(54.dp)
                                            .clip(CircleShape)
                                            .background(TrustDropColors.Accent.copy(alpha = 0.22f)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(
                                            Icons.Rounded.FolderOpen,
                                            contentDescription = null,
                                            tint = TrustDropColors.AccentSoft,
                                            modifier = Modifier.size(28.dp),
                                        )
                                    }
                                    Spacer(Modifier.height(12.dp))
                                    Text(
                                        "Pick Files from Device Storage",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.W700,
                                        fontSize = 17.sp,
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(
                                        "Camera QR scanner opens right after you select files",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontSize = 13.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        } else {
                            SectionHeader(
                                title = "Ready to Send (${files.size})",
                                actionLabel = "Add Files",
                                onAction = { launchFilePicker() },
                            )
                            GroupedCard {
                                files.forEachIndexed { idx, file ->
                                    if (idx > 0) GroupedDivider()
                                    QuickPickedFileRow(
                                        file = file,
                                        onRemove = {
                                            files = files.filterNot { it.id == file.id }
                                            if (files.isEmpty()) {
                                                store.clearPendingSharedFiles()
                                            }
                                        },
                                    )
                                }
                            }

                            Spacer(Modifier.height(16.dp))
                            SectionHeader(title = "Scan Receiver QR Code")

                            if (!sendError.isNullOrBlank()) {
                                Box(
                                    modifier = Modifier
                                        .padding(horizontal = PAGE_GUTTER, vertical = 6.dp)
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(TrustDropColors.Error.copy(alpha = 0.14f))
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                ) {
                                    Text(
                                        text = sendError.orEmpty(),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontSize = 13.sp,
                                        color = TrustDropColors.Error,
                                    )
                                }
                            }

                            Box(Modifier.padding(horizontal = PAGE_GUTTER)) {
                                if (isStartingSend) {
                                    GroupedCard {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(24.dp),
                                            horizontalArrangement = Arrangement.Center,
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(22.dp),
                                                strokeWidth = 2.5.dp,
                                                color = TrustDropColors.AccentSoft,
                                            )
                                            Spacer(Modifier.width(12.dp))
                                            Text(
                                                "Connecting & starting Quick Transfer…",
                                                style = MaterialTheme.typography.titleMedium,
                                                fontSize = 14.sp,
                                            )
                                        }
                                    }
                                } else {
                                    QrScannerPanel(
                                        prompt = "Scan the receiver's Quick Transfer QR code to send immediately",
                                        codePlaceholder = "trustdrop://quick-drop/...",
                                        primaryActionLabel = "Send to QR Code",
                                        onPayloadDetected = { payload ->
                                            if (isStartingSend) return@QrScannerPanel
                                            isStartingSend = true
                                            sendError = null
                                            store.startQuickSendTransfer(
                                                files = files,
                                                rawQrPayload = payload,
                                                onStarted = {
                                                    isStartingSend = false
                                                    onTransferStarted()
                                                },
                                                onFailure = { msg ->
                                                    isStartingSend = false
                                                    sendError = msg
                                                },
                                            )
                                        },
                                    )
                                }
                            }

                            Spacer(Modifier.height(12.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = PAGE_GUTTER),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    Icons.Rounded.Bolt,
                                    contentDescription = null,
                                    tint = TrustDropColors.AccentSoft,
                                    modifier = Modifier.size(15.dp),
                                )
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = "Automatic path (${store.resolveAutoTransferPath().label})",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }

            if (mode != null) {
                Spacer(Modifier.height(16.dp))
                Box(Modifier.padding(horizontal = PAGE_GUTTER)) {
                    SecondaryCapsuleButton(
                        label = if (initialMode == null) "Back to Quick Transfer" else "Close",
                        onClick = {
                            if (initialMode == null) {
                                mode = null
                                sendError = null
                                isStartingSend = false
                            } else {
                                store.clearPendingSharedFiles()
                                onBack()
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun QuickPickedFileRow(
    file: PickedFileItem,
    onRemove: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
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
                modifier = Modifier.size(19.dp),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(
                file.name,
                style = MaterialTheme.typography.titleMedium,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                "${file.mimeLabel} · ${file.sizeLabel}",
                style = MaterialTheme.typography.bodyMedium,
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = "Remove",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .size(20.dp)
                .clickable(onClick = onRemove),
        )
    }
}
