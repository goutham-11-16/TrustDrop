package com.trustdrop.app.ui.screens

import androidx.compose.foundation.background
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Verified
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.trustdrop.app.data.TransferDirection
import com.trustdrop.app.data.TransferState
import com.trustdrop.app.state.TrustDropStore
import com.trustdrop.app.ui.components.EmptyStateCard
import com.trustdrop.app.ui.components.GroupedCard
import com.trustdrop.app.ui.components.GroupedDivider
import com.trustdrop.app.ui.components.LargePageHeader
import com.trustdrop.app.ui.components.PAGE_GUTTER
import com.trustdrop.app.ui.components.PrimaryCapsuleButton
import com.trustdrop.app.ui.components.SecondaryCapsuleButton
import com.trustdrop.app.ui.components.SectionHeader
import com.trustdrop.app.ui.components.StatusBadgePill
import com.trustdrop.app.ui.theme.TrustDropColors

@Composable
fun HistoryDetailsScreen(
    store: TrustDropStore,
    transferId: String,
    contentPadding: PaddingValues,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val item = store.transferHistory.firstOrNull { it.transferId == transferId }
    if (item == null) {
        LazyColumn(modifier = modifier.fillMaxSize(), contentPadding = contentPadding) {
            item {
                LargePageHeader(title = "Transfer Details")
                Spacer(Modifier.height(16.dp))
                EmptyStateCard(
                    icon = Icons.Rounded.ErrorOutline,
                    title = "Transfer record unavailable",
                    description = "This history record may have been cleared or has not synced yet.",
                )
            }
        }
        return
    }

    val isCompleted = item.state == TransferState.COMPLETED
    val isSending = item.direction == TransferDirection.SENDING
    val statusColor = when {
        isCompleted && item.sha256Verified -> TrustDropColors.TransferSuccess
        isCompleted -> TrustDropColors.AccentSoft
        else -> TrustDropColors.Error
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        item {
            LargePageHeader(
                title = "Transfer Details",
                subtitle = "${if (isSending) "Sent to" else "Received from"} ${item.peerName}",
            )
            Spacer(Modifier.height(12.dp))
        }

        item {
            GroupedCard(accentGlow = statusColor) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(statusColor.copy(alpha = 0.16f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = if (isSending) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                            contentDescription = null,
                            tint = statusColor,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            text = item.fileName,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.W700,
                            fontSize = 17.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(4.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            StatusBadgePill(text = item.state.label, color = statusColor)
                            if (item.sha256Verified) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        Icons.Rounded.Verified,
                                        contentDescription = null,
                                        tint = TrustDropColors.TransferSuccess,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = "SHA-256 Verified",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TrustDropColors.TransferSuccess,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(18.dp))
            SectionHeader(title = "Summary")
            GroupedCard {
                HistoryDetailRow(
                    label = "Direction",
                    value = if (isSending) "Sent from this device" else "Received on this device",
                )
                GroupedDivider()
                HistoryDetailRow(label = "Peer", value = item.peerName)
                GroupedDivider()
                HistoryDetailRow(label = "Target Device", value = item.deviceName)
                GroupedDivider()
                HistoryDetailRow(label = "File Size", value = item.fileSizeLabel)
                GroupedDivider()
                HistoryDetailRow(label = "Connection Path", value = item.path.label)
                GroupedDivider()
                HistoryDetailRow(
                    label = "Integrity Check",
                    value = if (item.sha256Verified) "SHA-256 verified match" else "Unverified",
                )
                GroupedDivider()
                HistoryDetailRow(label = "Recorded At", value = item.timestamp)
                GroupedDivider()
                HistoryDetailRow(label = "Transfer ID", value = item.transferId)
            }
        }

        item {
            Spacer(Modifier.height(20.dp))
            Column(
                modifier = Modifier.padding(horizontal = PAGE_GUTTER),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (isCompleted) {
                    PrimaryCapsuleButton(
                        label = "Open File",
                        containerColor = TrustDropColors.Accent,
                        contentColor = Color.White,
                        onClick = { store.openHistoryFile(item) },
                        leading = {
                            Icon(
                                Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = null,
                                tint = Color.White,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                    )
                    SecondaryCapsuleButton(
                        label = "Show in Folder",
                        onClick = { store.openHistoryFolder(item) },
                    )
                }
                SecondaryCapsuleButton(
                    label = "Back",
                    onClick = onBack,
                )
            }
        }
    }
}

@Composable
private fun HistoryDetailRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 13.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            fontSize = 14.sp,
            fontWeight = FontWeight.W600,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
