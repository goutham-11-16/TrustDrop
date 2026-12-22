export type DeviceType = 'PHONE' | 'ANDROID_TV' | 'DESKTOP' | 'WEB';
export type ContactStatus = 'ACCEPTED' | 'PENDING_INCOMING' | 'PENDING_OUTGOING' | 'BLOCKED';
export type TransferPermission = 'ALWAYS_ACCEPT' | 'ASK_EVERY_TIME' | 'BLOCK';
export type GroupRole = 'OWNER' | 'ADMIN' | 'MEMBER';
export type TransferPath = 'LAN_DIRECT' | 'WEBRTC_P2P' | 'TURN_RELAY';
export type TransferDirection = 'SENDING' | 'RECEIVING';
export type TransferState = 'TRANSFERRING' | 'PAUSED' | 'VERIFYING' | 'COMPLETED' | 'FAILED' | 'CANCELLED';
export type ThemeMode = 'SYSTEM' | 'DARK' | 'LIGHT';

export interface UserProfile {
  userId: string;
  username: string;
  displayName: string;
  inviteCode: string;
  createdAt: string;
}

export interface UserDevice {
  deviceId: string;
  name: string;
  type: DeviceType;
  isOnline: boolean;
  lastSeen: string;
  registeredAt: string;
  publicKeyFingerprint: string;
  isCurrentDevice: boolean;
  isRevoked: boolean;
  isOwner?: boolean;
  isShared?: boolean;
}

export interface SharedDeviceMember {
  userId: string;
  username: string;
  displayName: string;
  role: string;
  createdAt: string;
}

export interface TrustedContact {
  contactId: string;
  userId: string;
  username: string;
  displayName: string;
  nickname: string | null;
  isFavourite: boolean;
  status: ContactStatus;
  permission: TransferPermission;
  devices: UserDevice[];
}

export interface GroupMember {
  userId: string;
  name: string;
  username: string;
  role: GroupRole;
  isOnline: boolean;
  deviceCount: number;
}

export interface TrustGroup {
  groupId: string;
  name: string;
  description: string;
  members: GroupMember[];
  createdAt: string;
}

export interface ActiveTransfer {
  transferId: string;
  fileName: string;
  fileSizeLabel: string;
  totalBytes: number;
  transferredBytes: number;
  progress: number;
  speedLabel: string;
  etaLabel: string;
  direction: TransferDirection;
  peerName: string;
  peerUsername: string;
  deviceId: string;
  deviceName: string;
  path: TransferPath;
  state: TransferState;
  sha256Preview: string;
}

export interface TransferHistoryItem {
  transferId: string;
  fileName: string;
  fileSizeLabel: string;
  fileSizeBytes?: number;
  direction: TransferDirection;
  peerName: string;
  deviceName: string;
  path: TransferPath;
  state: TransferState;
  sha256Verified: boolean;
  sha256Hash?: string;
  timestamp: string;
  localPath?: string;
}

export interface IncomingTransferRequest {
  requestId: string;
  fromDeviceId: string;
  fromUserId: string;
  senderName: string;
  senderUsername: string;
  senderDeviceName: string;
  fileName: string;
  fileSizeBytes: number;
  fileSizeLabel: string;
  sha256Expected: string;
  transferPath: TransferPath;
  quickToken?: string;
  lanIps?: string[];
  lanPort?: number;
  lanToken?: string;
  autoAcceptHint?: boolean;
}

export interface AppNotification {
  id: string;
  title: string;
  body: string;
  kind: 'FRIEND_REQUEST' | 'TRANSFER' | 'SECURITY' | 'INFO';
  unread: boolean;
  timestamp: string;
  relatedContactId?: string;
}

export interface QuickSendFileSummary {
  name: string;
  sizeBytes: number;
}

export interface QuickDropSession {
  quickToken: string;
  roomPhrase?: string | null;
  role?: 'receive' | 'send';
  fileSummary?: QuickSendFileSummary[] | null;
  deviceId: string;
  deviceName: string;
  displayName: string;
  username: string;
  expiresAt: string;
  qrPayload: string;
}

export interface QuickDropPeer {
  quickToken: string;
  roomPhrase?: string | null;
  role?: 'receive' | 'send';
  fileSummary?: QuickSendFileSummary[] | null;
  userId: string;
  displayName: string;
  username: string;
  deviceId: string;
  deviceName: string;
  isOnline: boolean;
  expiresAt: string;
}

export interface TrustDropSettings {
  themeMode: ThemeMode;
  liquidGlassEnabled: boolean;
  reduceBlur: boolean;
  preferLanDirect: boolean;
  allowTurnFallback: boolean;
  autoVerifySha256: boolean;
  autoAcceptOwnDevices: boolean;
  notificationsEnabled: boolean;
  fcmPushEnabled: boolean;
  alwaysReadyEnabled: boolean;
  defaultPermission: TransferPermission;
  saveDirectory: string;
}

export interface AuthResult {
  token: string;
  refreshToken?: string;
  expiresInSeconds: number;
  user: UserProfile;
  device: UserDevice;
  recoveryKey?: string;
  googleEmail?: string;
  isNewAccount?: boolean;
  deletionCancelledOnLogin?: boolean;
  previousDeletionScheduledFor?: string;
}

export interface RecoveryStatusInfo {
  hasRecoveryKey: boolean;
  passkeyCount: number;
  googleEmail?: string | null;
}

export interface DeviceLinkStartInfo {
  linkId: string;
  linkToken: string;
  linkCode: string;
  qrPayload: string;
  expiresAt: string;
}

export interface DeviceLinkPollResult {
  status: 'PENDING' | 'APPROVED' | 'EXPIRED';
  authResult?: AuthResult;
}

export interface DataDeletionResult {
  requestId: string;
  scope: 'HISTORY_ONLY' | 'FULL_ACCOUNT';
  deletedHistoryCount: number;
  deletedNotificationCount: number;
  scheduledForPermanentDeletion: boolean;
  accountDeleted: boolean;
  gracePeriodDays: number;
  deletionScheduledFor?: string;
}

export interface IceServerSpec {
  urls: string[];
  username?: string;
  credential?: string;
}

