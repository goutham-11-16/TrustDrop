package com.trustdrop.app.data

import androidx.compose.ui.graphics.Color
import com.trustdrop.app.ui.theme.ThemeMode

enum class DeviceType(val label: String) {
    PHONE("Phone"),
    ANDROID_TV("Android TV"),
    DESKTOP("Desktop"),
}

enum class ContactStatus {
    ACCEPTED,
    PENDING_INCOMING,
    PENDING_OUTGOING,
    BLOCKED,
}

enum class TransferPermission(val label: String, val shortLabel: String) {
    ALWAYS_ACCEPT("Always accept", "Always"),
    ASK_EVERY_TIME("Ask every time", "Ask"),
    BLOCK("Block", "Blocked"),
}

enum class GroupRole(val label: String) {
    OWNER("Owner"),
    ADMIN("Admin"),
    MEMBER("Member"),
}

enum class TransferPath(val label: String) {
    LAN_DIRECT("Local LAN"),
    WEBRTC_P2P("WebRTC P2P"),
    TURN_RELAY("TURN Relay"),
}

enum class TransferDirection {
    SENDING,
    RECEIVING,
}

enum class TransferState(val label: String) {
    TRANSFERRING("Transferring"),
    PAUSED("Paused"),
    VERIFYING("Verifying SHA-256"),
    COMPLETED("Completed"),
    FAILED("Failed"),
    CANCELLED("Cancelled"),
}

enum class FileCategory(val label: String) {
    ALL("All"),
    IMAGE("Images"),
    VIDEO("Videos"),
    DOCUMENT("Docs"),
    ARCHIVE("Archives"),
}

data class UserProfile(
    val userId: String,
    val username: String,
    val displayName: String,
    val inviteCode: String,
    val createdAt: String,
)

data class UserDevice(
    val deviceId: String,
    val name: String,
    val type: DeviceType,
    val isOnline: Boolean,
    val lastSeen: String,
    val registeredAt: String,
    val publicKeyFingerprint: String,
    val isCurrentDevice: Boolean = false,
    val isRevoked: Boolean = false,
    val isOwner: Boolean = true,
    val isShared: Boolean = false,
)

data class SharedDeviceMember(
    val userId: String,
    val username: String,
    val displayName: String,
    val role: String,
    val createdAt: String,
)

data class TrustedContact(
    val contactId: String,
    val userId: String,
    val username: String,
    val displayName: String,
    val nickname: String?,
    val avatarColor: Color,
    val isFavourite: Boolean,
    val status: ContactStatus,
    val permission: TransferPermission,
    val devices: List<UserDevice>,
) {
    val effectiveName: String
        get() = nickname?.takeIf { it.isNotBlank() } ?: displayName

    val isOnline: Boolean
        get() = devices.any { it.isOnline && !it.isRevoked }

    val initials: String
        get() = effectiveName
            .split(" ")
            .filter { it.isNotBlank() }
            .take(2)
            .joinToString("") { it.first().uppercase() }
            .ifBlank { username.removePrefix("@").take(2).uppercase() }
}

data class GroupMember(
    val userId: String,
    val name: String,
    val username: String,
    val avatarColor: Color,
    val role: GroupRole,
    val isOnline: Boolean,
    val deviceCount: Int,
)

data class TrustGroup(
    val groupId: String,
    val name: String,
    val description: String,
    val accentColor: Color,
    val members: List<GroupMember>,
    val createdAt: String,
) {
    val onlineCount: Int get() = members.count { it.isOnline }
}

data class PickedFileItem(
    val id: String,
    val name: String,
    val sizeBytes: Long,
    val sizeLabel: String,
    val category: FileCategory,
    val mimeLabel: String,
    val contentUri: String? = null,
)

data class ActiveTransfer(
    val transferId: String,
    val fileName: String,
    val fileSizeLabel: String,
    val totalBytes: Long,
    val transferredBytes: Long,
    val progress: Float,
    val speedLabel: String,
    val etaLabel: String,
    val direction: TransferDirection,
    val peerName: String,
    val peerUsername: String,
    val deviceName: String,
    val path: TransferPath,
    val state: TransferState,
    val sha256Preview: String,
)

data class TransferHistoryItem(
    val transferId: String,
    val fileName: String,
    val fileSizeLabel: String,
    val direction: TransferDirection,
    val peerName: String,
    val deviceName: String,
    val path: TransferPath,
    val state: TransferState,
    val sha256Verified: Boolean,
    val timestamp: String,
    val localUri: String? = null,
)

data class IncomingTransferRequest(
    val requestId: String,
    val senderName: String,
    val senderUsername: String,
    val senderDeviceId: String = "",
    val senderDeviceName: String,
    val fileName: String,
    val fileTypeLabel: String,
    val fileSizeLabel: String,
    val totalBytes: Long,
    val path: TransferPath,
    val sha256Expected: String,
)

enum class NotificationKind {
    FRIEND_REQUEST,
    INCOMING_TRANSFER,
    TRANSFER_DONE,
    DEVICE_ALERT,
    GROUP_INVITE,
}

data class AppNotification(
    val id: String,
    val kind: NotificationKind,
    val title: String,
    val body: String,
    val timestamp: String,
    val unread: Boolean,
    val relatedContactId: String? = null,
)

data class AppSettingsState(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val liquidGlassEnabled: Boolean = true,
    val reduceBlur: Boolean = false,
    val preferLanDirect: Boolean = true,
    val allowTurnFallback: Boolean = true,
    val autoVerifySha256: Boolean = true,
    val autoAcceptOwnDevices: Boolean = true,
    val defaultPermission: TransferPermission = TransferPermission.ASK_EVERY_TIME,
    val notificationsEnabled: Boolean = true,
    val saveRelativePath: String = "Download/TrustDrop",
    val saveTreeUri: String? = null,
    val saveTreeLabel: String = "",
    val fcmPushEnabled: Boolean = true,
    val alwaysReadyEnabled: Boolean = false,
    val backendUrl: String = "https://3000-agrfsfzpytccx5pfvelbqk77cu.instabox.tech",
    val backupBackendUrl: String = "https://trustdrop-backend-three.vercel.app",
)

data class RecoveryStatusInfo(
    val hasRecoveryKey: Boolean = false,
    val recoveryKeyUpdatedAt: String? = null,
    val passkeyCount: Int = 0,
    val googleEmail: String? = null,
)

data class DeviceLinkStartInfo(
    val linkId: String,
    val linkToken: String,
    val linkCode: String,
    val expiresAt: String,
    val qrPayload: String,
)

data class DeviceLinkPollResult(
    val status: String,
    val token: String? = null,
    val refreshToken: String? = null,
    val user: UserProfile? = null,
    val device: UserDevice? = null,
    val deletionCancelledOnLogin: Boolean = false,
    val previousDeletionScheduledFor: String? = null,
)

data class PasskeyChallengeOptions(
    val challengeId: String,
    val optionsJson: String,
)

data class DataDeletionResult(
    val requestId: String,
    val scope: String,
    val accountDeleted: Boolean,
    val scheduledForPermanentDeletion: Boolean = false,
    val gracePeriodDays: Int = 30,
    val deletionScheduledFor: String? = null,
    val deletedHistoryCount: Int = 0,
    val deletedNotificationCount: Int = 0,
    val processedAt: String = "",
)

data class QuickDropSession(
    val quickToken: String,
    val roomPhrase: String? = null,
    val role: String = "receive",
    val deviceId: String,
    val deviceName: String,
    val displayName: String,
    val username: String,
    val expiresAt: String,
    val qrPayload: String,
)

data class QuickDropPeer(
    val quickToken: String,
    val roomPhrase: String? = null,
    val role: String = "receive",
    val userId: String,
    val displayName: String,
    val username: String,
    val deviceId: String,
    val deviceName: String,
    val isOnline: Boolean,
    val expiresAt: String,
)

data class TvPairSessionStart(
    val pairToken: String,
    val tvDeviceId: String,
    val tvName: String,
    val shared: Boolean,
    val expiresAt: String,
    val qrPayload: String,
)

data class TvPairPollResult(
    val status: String,
    val userId: String? = null,
    val deviceId: String? = null,
    val tvName: String? = null,
    val token: String? = null,
    val refreshToken: String? = null,
    val expiresInSeconds: Int = 604800,
)
