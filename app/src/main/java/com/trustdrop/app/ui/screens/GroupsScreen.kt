package com.trustdrop.app.ui.screens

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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import com.trustdrop.app.data.ContactStatus
import com.trustdrop.app.data.GroupRole
import com.trustdrop.app.data.TrustGroup
import com.trustdrop.app.state.TrustDropStore
import com.trustdrop.app.ui.components.AvatarCircle
import com.trustdrop.app.ui.components.EmptyStateCard
import com.trustdrop.app.ui.components.GroupedCard
import com.trustdrop.app.ui.components.GroupedDivider
import com.trustdrop.app.ui.components.LargePageHeader
import com.trustdrop.app.ui.components.PAGE_GUTTER
import com.trustdrop.app.ui.components.PrimaryCapsuleButton
import com.trustdrop.app.ui.components.RefreshIconButton
import com.trustdrop.app.ui.components.SearchField
import com.trustdrop.app.ui.components.SectionHeader
import com.trustdrop.app.ui.components.ShimmerSkeletonCard
import com.trustdrop.app.ui.components.StatusBadgePill
import com.trustdrop.app.ui.components.TrustDropPullToRefresh
import com.trustdrop.app.ui.components.bouncyPress
import com.trustdrop.app.ui.components.liquidGlass
import com.trustdrop.app.ui.theme.TrustDropColors

@Composable
fun GroupsScreen(
    store: TrustDropStore,
    contentPadding: PaddingValues,
    onOpenGroup: (String) -> Unit,
    onSendToGroup: (TrustGroup) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by remember { mutableStateOf("") }
    var showCreateSheet by remember { mutableStateOf(false) }

    val filtered = if (query.isBlank()) store.groups else {
        store.groups.filter {
            it.name.contains(query, ignoreCase = true) ||
                it.description.contains(query, ignoreCase = true)
        }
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
                title = "Groups",
                subtitle = "Share files with teams, family, or home devices",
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
                    placeholder = "Search groups",
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                RefreshIconButton(
                    isRefreshing = store.isRefreshing,
                    onClick = { store.manualRefresh() },
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .bouncyPress { showCreateSheet = true }
                        .liquidGlass(RoundedCornerShape(14.dp), surfaceTint = TrustDropColors.Accent, elevation = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "Create Group", tint = Color.White)
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        if (store.isInitialLoading && filtered.isEmpty()) {
            item {
                ShimmerSkeletonCard(rowCount = 3)
            }
        } else if (filtered.isEmpty()) {
            item {
                EmptyStateCard(
                    icon = Icons.Rounded.Groups,
                    title = "No groups yet",
                    description = "Create a group to quickly share files with multiple trusted people.",
                )
            }
        } else {
            item {
                GroupedCard {
                    filtered.forEachIndexed { idx, group ->
                        if (idx > 0) GroupedDivider()
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onOpenGroup(group.groupId) }
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(46.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(Icons.Rounded.Groups, contentDescription = null, tint = TrustDropColors.AccentSoft, modifier = Modifier.size(24.dp))
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(group.name, style = MaterialTheme.typography.titleMedium, fontSize = 15.sp)
                                Text(
                                    "${group.members.size} members · ${group.onlineCount} online",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontSize = 12.sp,
                                    color = TrustDropColors.Online,
                                )
                                Text(
                                    group.description,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontSize = 12.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .clickable { onSendToGroup(group) }
                                    .padding(horizontal = 11.dp, vertical = 7.dp),
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Rounded.Send, contentDescription = null, modifier = Modifier.size(13.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("Drop", style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    }

    if (showCreateSheet) {
        CreateGroupSheet(
            store = store,
            onDismiss = { showCreateSheet = false },
        )
    }
}

@Composable
fun GroupDetailsScreen(
    store: TrustDropStore,
    groupId: String,
    contentPadding: PaddingValues,
    onSendToGroup: (TrustGroup) -> Unit,
    onBack: () -> Unit,
) {
    val group = store.groups.firstOrNull { it.groupId == groupId }
    if (group == null) {
        Box(Modifier.fillMaxSize().padding(contentPadding), contentAlignment = Alignment.Center) {
            Text("Group not found", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }

    var showRenameDialog by remember { mutableStateOf(false) }
    var renameText by remember(group.name) { mutableStateOf(group.name) }
    var showAddMemberSheet by remember { mutableStateOf(false) }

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
                Box(
                    modifier = Modifier
                        .size(74.dp)
                        .clip(RoundedCornerShape(22.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Groups, contentDescription = null, tint = TrustDropColors.AccentSoft, modifier = Modifier.size(38.dp))
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(group.name, style = MaterialTheme.typography.headlineMedium)
                    IconButton(onClick = { showRenameDialog = true }) {
                        Icon(Icons.Rounded.Edit, contentDescription = "Rename", modifier = Modifier.size(18.dp))
                    }
                }
                Text(
                    group.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(16.dp))
                PrimaryCapsuleButton(
                    label = "Send Files to Group",
                    containerColor = TrustDropColors.Accent,
                    contentColor = Color.White,
                    onClick = { onSendToGroup(group) },
                    leading = { Icon(Icons.Rounded.Send, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp)) },
                )
            }
        }

        item {
            Spacer(Modifier.height(14.dp))
            GroupedCard {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Security, contentDescription = null, tint = TrustDropColors.AccentSoft, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "Group membership never overrides individual contact or device block policies.",
                        style = MaterialTheme.typography.bodyMedium,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item {
            Spacer(Modifier.height(18.dp))
            SectionHeader(
                title = "Members (${group.members.size})",
                actionLabel = "Add",
                onAction = { showAddMemberSheet = true },
            )
            GroupedCard {
                group.members.forEachIndexed { idx, member ->
                    if (idx > 0) GroupedDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AvatarCircle(
                            initials = member.name,
                            size = 42.dp,
                            isOnline = member.isOnline,
                            isAccent = member.role == GroupRole.OWNER,
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(member.name, style = MaterialTheme.typography.titleMedium, fontSize = 15.sp)
                                Spacer(Modifier.width(6.dp))
                                StatusBadgePill(
                                    text = member.role.label,
                                    color = if (member.role == GroupRole.OWNER) TrustDropColors.AccentSoft else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                "${member.username} · ${member.deviceCount} device(s)",
                                style = MaterialTheme.typography.bodyMedium,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (member.role != GroupRole.OWNER) {
                            IconButton(onClick = { store.removeMemberFromGroup(group.groupId, member.userId) }) {
                                Icon(
                                    Icons.Rounded.PersonRemove,
                                    contentDescription = "Remove",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(18.dp))
            GroupedCard {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            store.leaveOrDeleteGroup(group.groupId)
                            onBack()
                        }
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, tint = TrustDropColors.Error, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text("Delete Group", style = MaterialTheme.typography.titleMedium, color = TrustDropColors.Error)
                }
            }
        }
    }
    }

    if (showRenameDialog) {
        AlertDialog(
            onDismissRequest = { showRenameDialog = false },
            title = { Text("Rename Group") },
            text = {
                OutlinedTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    label = { Text("Group name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        store.renameGroup(group.groupId, renameText)
                        showRenameDialog = false
                    },
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameDialog = false }) { Text("Cancel") }
            },
        )
    }

    if (showAddMemberSheet) {
        AddMemberSheet(
            store = store,
            group = group,
            onDismiss = { showAddMemberSheet = false },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreateGroupSheet(
    store: TrustDropStore,
    onDismiss: () -> Unit,
) {
    var name by remember { mutableStateOf("") }
    var description by remember { mutableStateOf("") }
    var selectedIds by remember { mutableStateOf(setOf<String>()) }
    val accepted = store.contacts.filter { it.status == ContactStatus.ACCEPTED }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Text("Create Group", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(14.dp))
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Group name") },
                placeholder = { Text("e.g. Family, Project Team") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = description,
                onValueChange = { description = it },
                label = { Text("Description (optional)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(14.dp))
            Text("Select Trusted Members", style = MaterialTheme.typography.titleMedium, fontSize = 14.sp)
            Spacer(Modifier.height(8.dp))
            accepted.forEach { contact ->
                val checked = contact.contactId in selectedIds
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable {
                            selectedIds = if (checked) selectedIds - contact.contactId else selectedIds + contact.contactId
                        }
                        .padding(vertical = 8.dp, horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    AvatarCircle(contact.initials, contact.avatarColor, size = 36.dp, isOnline = contact.isOnline)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(contact.effectiveName, style = MaterialTheme.typography.titleMedium, fontSize = 14.sp)
                        Text(contact.username, style = MaterialTheme.typography.bodyMedium, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Icon(
                        Icons.Rounded.CheckCircle,
                        contentDescription = null,
                        tint = if (checked) TrustDropColors.AccentSoft else MaterialTheme.colorScheme.outline,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            PrimaryCapsuleButton(
                label = "Create Group",
                enabled = name.isNotBlank(),
                containerColor = TrustDropColors.Accent,
                contentColor = Color.White,
                onClick = {
                    store.createGroup(name, description, selectedIds)
                    onDismiss()
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AddMemberSheet(
    store: TrustDropStore,
    group: TrustGroup,
    onDismiss: () -> Unit,
) {
    val existingUserIds = group.members.map { it.userId }.toSet()
    val candidates = store.contacts.filter {
        it.status == ContactStatus.ACCEPTED && it.userId !in existingUserIds
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
        ) {
            Text("Add Member to ${group.name}", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(12.dp))
            if (candidates.isEmpty()) {
                Text(
                    "All trusted contacts are already in this group.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                candidates.forEach { contact ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable {
                                store.addMemberToGroup(group.groupId, contact)
                                onDismiss()
                            }
                            .padding(vertical = 10.dp, horizontal = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        AvatarCircle(contact.initials, contact.avatarColor, size = 40.dp, isOnline = contact.isOnline)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(contact.effectiveName, style = MaterialTheme.typography.titleMedium, fontSize = 15.sp)
                            Text(contact.username, style = MaterialTheme.typography.bodyMedium, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Icon(Icons.Rounded.GroupAdd, contentDescription = "Add", tint = TrustDropColors.AccentSoft)
                    }
                }
            }
        }
    }
}
