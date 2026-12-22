import {
  AppNotification,
  AuthResult,
  DataDeletionResult,
  DeviceLinkPollResult,
  DeviceLinkStartInfo,
  DeviceType,
  IceServerSpec,
  QuickDropPeer,
  QuickDropSession,
  RecoveryStatusInfo,
  SharedDeviceMember,
  TransferDirection,
  TransferHistoryItem,
  TransferPath,
  TransferPermission,
  TransferState,
  TrustGroup,
  TrustedContact,
  UserDevice,
  UserProfile,
} from '../types/trustdrop';

export const DEFAULT_BACKEND_URL =
  import.meta.env.DEV && typeof window !== 'undefined'
    ? window.location.origin
    : 'https://3000-agrfsfzpytccx5pfvelbqk77cu.instabox.tech';
export const DEFAULT_BACKUP_BACKEND_URL =
  import.meta.env.DEV && typeof window !== 'undefined'
    ? window.location.origin
    : 'https://trustdrop-backend-three.vercel.app';

export class ApiError extends Error {
  constructor(
    public statusCode: number,
    message: string,
  ) {
    super(message);
  }
}

export function normalizeServerUrl(url?: string | null): string {
  const clean = (url || '').trim().replace(/\/+$/, '');
  return clean || DEFAULT_BACKEND_URL;
}

export function apiEndpoint(serverUrl: string, path: string): string {
  const base = normalizeServerUrl(serverUrl);
  return base.endsWith('/api/v1') ? `${base}${path}` : `${base}/api/v1${path}`;
}

export function wsEndpoint(serverUrl: string): string {
  const base = normalizeServerUrl(serverUrl).replace(/\/api\/v1$/, '');
  if (base.startsWith('https://')) return `wss://${base.slice(8)}/ws`;
  if (base.startsWith('http://')) return `ws://${base.slice(7)}/ws`;
  return `ws://${base}/ws`;
}

async function rawRequest(
  url: string,
  opts: { method?: string; headers?: Record<string, string>; body?: string },
): Promise<{ status: number; ok: boolean; text: string }> {
  const resp = await fetch(url, {
    method: opts.method || 'GET',
    headers: opts.headers,
    body: opts.body,
  });
  const text = await resp.text();
  return { status: resp.status, ok: resp.ok, text };
}

export async function requestJson<T = Record<string, unknown>>(
  serverUrl: string,
  path: string,
  options: {
    method?: 'GET' | 'POST' | 'PATCH' | 'DELETE';
    token?: string | null;
    body?: unknown;
    backupServerUrl?: string | null;
  } = {},
): Promise<T> {
  const headers: Record<string, string> = {};
  if (options.body !== undefined) {
    headers['Content-Type'] = 'application/json';
  }
  if (options.token) {
    headers['Authorization'] = `Bearer ${options.token}`;
  }
  const bodyStr = options.body !== undefined ? JSON.stringify(options.body) : undefined;

  const attempt = async (base: string) => {
    const res = await rawRequest(apiEndpoint(base, path), {
      method: options.method || 'GET',
      headers,
      body: bodyStr,
    });
    let parsed: Record<string, unknown> = {};
    if (res.text && res.text.trim()) {
      try {
        parsed = JSON.parse(res.text);
      } catch {
        parsed = {};
      }
    }
    if (!res.ok) {
      const serverErr = typeof parsed.error === 'string' ? parsed.error.trim() : '';
      let detailHint = '';
      const details = parsed.details as
        | { formErrors?: unknown[]; fieldErrors?: Record<string, unknown[]> }
        | undefined;
      if (details && typeof details === 'object') {
        const formFirst = Array.isArray(details.formErrors) ? details.formErrors.find((v) => typeof v === 'string') : undefined;
        if (typeof formFirst === 'string' && formFirst.trim()) {
          detailHint = formFirst.trim();
        } else if (details.fieldErrors && typeof details.fieldErrors === 'object') {
          for (const [field, msgs] of Object.entries(details.fieldErrors)) {
            if (Array.isArray(msgs) && typeof msgs[0] === 'string' && msgs[0].trim()) {
              detailHint = `${field}: ${msgs[0].trim()}`;
              break;
            }
          }
        }
      }
      const combinedServerErr =
        serverErr && detailHint ? `${serverErr} (${detailHint})` : serverErr;
      const msg =
        combinedServerErr && combinedServerErr.toLowerCase() !== 'something went wrong'
          ? combinedServerErr
          : res.status === 401
            ? 'Session expired — please sign in again'
            : res.status === 429
              ? 'Too many requests — please wait a moment'
              : res.status >= 500
                ? `Server temporarily unavailable (HTTP ${res.status})`
                : `Request failed (HTTP ${res.status})`;
      throw new ApiError(res.status, msg);
    }
    return parsed as T;
  };

  try {
    return await attempt(serverUrl);
  } catch (err) {
    const canFailover =
      options.backupServerUrl &&
      normalizeServerUrl(options.backupServerUrl) !== normalizeServerUrl(serverUrl) &&
      (!(err instanceof ApiError) || err.statusCode >= 500);
    if (canFailover && options.backupServerUrl) {
      return attempt(options.backupServerUrl);
    }
    throw err;
  }
}

export function parseUser(raw: Record<string, unknown>): UserProfile {
  return {
    userId: String(raw.userId || ''),
    username: String(raw.username || ''),
    displayName: String(raw.displayName || ''),
    inviteCode: String(raw.inviteCode || ''),
    createdAt: formatShortTs(String(raw.createdAt || '')),
  };
}

export function parseDevice(raw: Record<string, unknown>, isCurrentOverride?: boolean): UserDevice {
  const t = String(raw.type || 'PHONE');
  const type: DeviceType =
    t === 'ANDROID_TV' || t === 'DESKTOP' || t === 'WEB' ? t : 'PHONE';
  const isOnline = Boolean(raw.isOnline);
  const isRevoked = Boolean(raw.isRevoked);
  return {
    deviceId: String(raw.deviceId || ''),
    name: String(raw.name || 'Device'),
    type,
    isOnline,
    lastSeen: isRevoked ? 'Revoked' : isOnline ? 'Online' : formatShortTs(String(raw.lastSeen || '')) || 'Offline',
    registeredAt: formatShortTs(String(raw.registeredAt || '')) || 'Today',
    publicKeyFingerprint: String(raw.publicKeyFingerprint || 'ED25519'),
    isCurrentDevice: isCurrentOverride ?? Boolean(raw.isCurrentDevice),
    isRevoked,
    isOwner: raw.isOwner !== undefined ? Boolean(raw.isOwner) : true,
    isShared: Boolean(raw.isShared),
  };
}

export function parseContact(raw: Record<string, unknown>): TrustedContact {
  const statusRaw = String(raw.status || 'PENDING_OUTGOING');
  const status =
    statusRaw === 'ACCEPTED' ||
    statusRaw === 'PENDING_INCOMING' ||
    statusRaw === 'PENDING_OUTGOING' ||
    statusRaw === 'BLOCKED'
      ? statusRaw
      : 'PENDING_OUTGOING';
  const permRaw = String(raw.permission || 'ASK_EVERY_TIME');
  const permission =
    permRaw === 'ALWAYS_ACCEPT' || permRaw === 'ASK_EVERY_TIME' || permRaw === 'BLOCK'
      ? permRaw
      : 'ASK_EVERY_TIME';
  const nick = raw.nickname && raw.nickname !== 'null' ? String(raw.nickname) : null;
  const devices = Array.isArray(raw.devices)
    ? raw.devices.map((d) => parseDevice(d as Record<string, unknown>))
    : [];
  return {
    contactId: String(raw.contactId || ''),
    userId: String(raw.userId || ''),
    username: String(raw.username || ''),
    displayName: String(raw.displayName || ''),
    nickname: nick,
    isFavourite: Boolean(raw.isFavourite),
    status,
    permission,
    devices,
  };
}

export function parseGroup(raw: Record<string, unknown>): TrustGroup {
  const membersRaw = Array.isArray(raw.members) ? raw.members : [];
  return {
    groupId: String(raw.groupId || ''),
    name: String(raw.name || ''),
    description: String(raw.description || ''),
    createdAt: formatShortTs(String(raw.createdAt || '')),
    members: membersRaw.map((m) => {
      const mm = m as Record<string, unknown>;
      const r = String(mm.role || 'MEMBER');
      return {
        userId: String(mm.userId || ''),
        name: String(mm.name || ''),
        username: String(mm.username || ''),
        role: r === 'OWNER' || r === 'ADMIN' ? r : 'MEMBER',
        isOnline: Boolean(mm.isOnline),
        deviceCount: Number(mm.deviceCount || 0),
      };
    }),
  };
}

export function parseHistoryItem(raw: Record<string, unknown>): TransferHistoryItem {
  const dirRaw = String(raw.direction || 'RECEIVING');
  const direction: TransferDirection = dirRaw === 'SENDING' ? 'SENDING' : 'RECEIVING';
  const pathRaw = String(raw.transferPath || 'WEBRTC_P2P');
  const path: TransferPath =
    pathRaw === 'LAN_DIRECT' || pathRaw === 'TURN_RELAY' ? pathRaw : 'WEBRTC_P2P';
  const stateRaw = String(raw.status || 'COMPLETED');
  const state: TransferState =
    stateRaw === 'FAILED' || stateRaw === 'CANCELLED' ? stateRaw : 'COMPLETED';
  return {
    transferId: String(raw.transferId || ''),
    fileName: String(raw.fileName || 'file'),
    fileSizeLabel: formatBytesLabel(Number(raw.fileSizeBytes || 0)),
    fileSizeBytes: Number(raw.fileSizeBytes || 0),
    direction,
    peerName: String(raw.peerName || 'Unknown'),
    deviceName: String(raw.deviceName || 'Device'),
    path,
    state,
    sha256Verified: Boolean(raw.sha256Verified),
    sha256Hash: raw.sha256Hash ? String(raw.sha256Hash) : undefined,
    timestamp: formatShortTs(String(raw.createdAt || '')),
  };
}

export function parseNotification(raw: Record<string, unknown>): AppNotification {
  const kindRaw = String(raw.kind || 'INFO');
  const kind =
    kindRaw === 'FRIEND_REQUEST' || kindRaw === 'TRANSFER' || kindRaw === 'SECURITY'
      ? kindRaw
      : 'INFO';
  return {
    id: String(raw.id || ''),
    title: String(raw.title || ''),
    body: String(raw.body || ''),
    kind,
    unread: Boolean(raw.unread),
    timestamp: formatShortTs(String(raw.createdAt || '')),
    relatedContactId: raw.relatedContactId ? String(raw.relatedContactId) : undefined,
  };
}

function formatBytesLabel(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  const i = Math.min(units.length - 1, Math.floor(Math.log(bytes) / Math.log(1024)));
  const v = bytes / 1024 ** i;
  return `${v >= 100 || i === 0 ? v.toFixed(0) : v.toFixed(1)} ${units[i]}`;
}

export function formatShortTs(iso: string): string {
  if (!iso) return '';
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso.slice(0, 16);
  const now = Date.now();
  const diffMin = Math.round((now - d.getTime()) / 60000);
  if (diffMin < 1) return 'Just now';
  if (diffMin < 60) return `${diffMin}m ago`;
  if (diffMin < 1440) return `${Math.floor(diffMin / 60)}h ago`;
  return d.toLocaleDateString(undefined, { month: 'short', day: 'numeric' });
}

export function parseAuthResult(res: Record<string, unknown>): AuthResult {
  const userObj = (res.user || {}) as Record<string, unknown>;
  const deviceObj = (res.device || {}) as Record<string, unknown>;
  return {
    token: String(res.token || ''),
    refreshToken: res.refreshToken ? String(res.refreshToken) : undefined,
    expiresInSeconds: Number(res.expiresInSeconds || 900),
    user: parseUser(userObj),
    device: parseDevice(deviceObj, true),
    recoveryKey: res.recoveryKey ? String(res.recoveryKey) : undefined,
    googleEmail: res.googleEmail ? String(res.googleEmail) : undefined,
    isNewAccount: Boolean(res.isNewAccount),
    deletionCancelledOnLogin: Boolean(res.deletionCancelledOnLogin),
    previousDeletionScheduledFor: res.previousDeletionScheduledFor
      ? String(res.previousDeletionScheduledFor)
      : undefined,
  };
}

export const TrustDropApi = {
  async checkHealth(serverUrl: string): Promise<{ ok: boolean; fcmConfigured: boolean; dbDialect?: string }> {
    const res = await requestJson<Record<string, unknown>>(serverUrl, '/health');
    return {
      ok: res.status === 'ok' && res.dbConnected !== false,
      fcmConfigured: Boolean(res.fcmConfigured),
      dbDialect: res.dbDialect ? String(res.dbDialect) : undefined,
    };
  },

  async suggestUsername(serverUrl: string, backup?: string): Promise<string> {
    const res = await requestJson<{ username: string }>(serverUrl, '/usernames/suggest', { backupServerUrl: backup });
    return res.username;
  },

  async checkUsername(
    serverUrl: string,
    username: string,
    backup?: string,
  ): Promise<{ normalized: string; valid: boolean; available: boolean; reason?: string }> {
    return requestJson(serverUrl, `/usernames/check?username=${encodeURIComponent(username)}`, {
      backupServerUrl: backup,
    });
  },

  async register(
    serverUrl: string,
    params: { username: string; displayName: string; deviceName: string; deviceType: DeviceType; publicKey: string },
    backup?: string,
  ): Promise<AuthResult> {
    const res = await requestJson<Record<string, unknown>>(serverUrl, '/auth/register', {
      method: 'POST',
      body: params,
      backupServerUrl: backup,
    });
    return parseAuthResult(res);
  },

  async challengeAndVerify(
    serverUrl: string,
    deviceId: string,
    signNonce: (nonce: string) => Promise<string>,
    backup?: string,
  ): Promise<AuthResult> {
    const ch = await requestJson<{ challengeId: string; nonce: string }>(serverUrl, '/auth/challenge', {
      method: 'POST',
      body: { deviceId },
      backupServerUrl: backup,
    });
    const signature = await signNonce(ch.nonce);
    const ver = await requestJson<Record<string, unknown>>(serverUrl, '/auth/verify', {
      method: 'POST',
      body: { challengeId: ch.challengeId, signature },
      backupServerUrl: backup,
    });
    return parseAuthResult(ver);
  },

  async refreshTokens(
    serverUrl: string,
    refreshToken: string,
    backup?: string,
  ): Promise<{ token: string; refreshToken: string; expiresInSeconds: number }> {
    return requestJson(serverUrl, '/auth/refresh', {
      method: 'POST',
      body: { refreshToken },
      backupServerUrl: backup,
    });
  },

  async logout(serverUrl: string, token: string): Promise<void> {
    await requestJson(serverUrl, '/auth/logout', { method: 'POST', token, body: {} });
  },

  async getMe(
    serverUrl: string,
    token: string,
    backup?: string,
  ): Promise<{ user: UserProfile; devices: UserDevice[] }> {
    const res = await requestJson<Record<string, unknown>>(serverUrl, '/auth/me', {
      token,
      backupServerUrl: backup,
    });
    return {
      user: parseUser((res.user || {}) as Record<string, unknown>),
      devices: Array.isArray(res.devices)
        ? res.devices.map((d) => parseDevice(d as Record<string, unknown>))
        : [],
    };
  },

  async updateProfile(
    serverUrl: string,
    token: string,
    patch: { username?: string; displayName?: string },
    backup?: string,
  ): Promise<UserProfile> {
    const res = await requestJson<{ user: Record<string, unknown> }>(serverUrl, '/auth/profile', {
      method: 'PATCH',
      token,
      body: patch,
      backupServerUrl: backup,
    });
    return parseUser(res.user);
  },

  async rotateInviteCode(serverUrl: string, token: string, backup?: string): Promise<string> {
    const res = await requestJson<{ inviteCode: string }>(serverUrl, '/auth/invite-code/rotate', {
      method: 'POST',
      token,
      body: {},
      backupServerUrl: backup,
    });
    return res.inviteCode;
  },

  async getRecoveryStatus(serverUrl: string, token: string, backup?: string): Promise<RecoveryStatusInfo> {
    return requestJson(serverUrl, '/auth/recovery-status', { token, backupServerUrl: backup });
  },

  async rotateRecoveryKey(
    serverUrl: string,
    token: string,
    backup?: string,
  ): Promise<{ recoveryKey: string; qrPayload: string }> {
    return requestJson(serverUrl, '/auth/recovery-key/rotate', {
      method: 'POST',
      token,
      body: {},
      backupServerUrl: backup,
    });
  },

  async recoverWithKey(
    serverUrl: string,
    params: {
      usernameOrHandle: string;
      recoveryKey: string;
      deviceName: string;
      deviceType: DeviceType;
      publicKey: string;
    },
    backup?: string,
  ): Promise<AuthResult> {
    const res = await requestJson<Record<string, unknown>>(serverUrl, '/auth/recover', {
      method: 'POST',
      body: params,
      backupServerUrl: backup,
    });
    return parseAuthResult(res);
  },

  async signInWithGoogle(
    serverUrl: string,
    params: {
      idToken: string;
      deviceName: string;
      deviceType: DeviceType;
      publicKey: string;
      preferredUsername?: string;
      displayName?: string;
    },
    backup?: string,
  ): Promise<AuthResult> {
    const res = await requestJson<Record<string, unknown>>(serverUrl, '/auth/google', {
      method: 'POST',
      body: params,
      backupServerUrl: backup,
    });
    return parseAuthResult(res);
  },

  async linkGoogleAccount(
    serverUrl: string,
    token: string,
    params: { idToken: string; mergeExisting?: boolean },
    backup?: string,
  ): Promise<{ googleEmail: string; merged?: boolean; mergedFromUsername?: string; authResult?: AuthResult }> {
    const res = await requestJson<Record<string, unknown>>(serverUrl, '/auth/google/link', {
      method: 'POST',
      token,
      body: params,
      backupServerUrl: backup,
    });
    return {
      googleEmail: String(res.googleEmail || ''),
      merged: Boolean(res.merged),
      mergedFromUsername: res.mergedFromUsername ? String(res.mergedFromUsername) : undefined,
      authResult: res.token ? parseAuthResult(res) : undefined,
    };
  },

  async startDeviceLink(
    serverUrl: string,
    params: { deviceName: string; deviceType: DeviceType; publicKey: string },
    backup?: string,
  ): Promise<DeviceLinkStartInfo> {
    return requestJson(serverUrl, '/auth/link/start', {
      method: 'POST',
      body: params,
      backupServerUrl: backup,
    });
  },

  async pollDeviceLink(
    serverUrl: string,
    linkId: string,
    linkToken: string,
    backup?: string,
  ): Promise<DeviceLinkPollResult> {
    const res = await requestJson<Record<string, unknown>>(
      serverUrl,
      `/auth/link/${encodeURIComponent(linkId)}?linkToken=${encodeURIComponent(linkToken)}`,
      { backupServerUrl: backup },
    );
    const status = res.status === 'APPROVED' || res.status === 'EXPIRED' ? res.status : 'PENDING';
    return {
      status,
      authResult: status === 'APPROVED' && res.token ? parseAuthResult(res) : undefined,
    };
  },

  async approveDeviceLink(
    serverUrl: string,
    token: string,
    linkTokenOrCode: string,
    backup?: string,
  ): Promise<UserDevice> {
    const res = await requestJson<{ device: Record<string, unknown> }>(serverUrl, '/auth/link/approve', {
      method: 'POST',
      token,
      body: { linkTokenOrCode },
      backupServerUrl: backup,
    });
    return parseDevice(res.device);
  },

  async getPasskeyRegisterOptions(serverUrl: string, token: string, backup?: string) {
    const res = await requestJson<{
      challengeId: string;
      options?: PublicKeyCredentialCreationOptionsJSON;
      optionsJson?: PublicKeyCredentialCreationOptionsJSON;
    }>(
      serverUrl,
      '/auth/passkey/register/options',
      { method: 'POST', token, body: {}, backupServerUrl: backup },
    );
    const optionsJson = res.optionsJson ?? res.options;
    if (!res.challengeId || !optionsJson?.challenge) {
      throw new Error('Server returned invalid passkey registration options');
    }
    return { challengeId: res.challengeId, optionsJson };
  },

  async verifyPasskeyRegister(
    serverUrl: string,
    token: string,
    params: { challengeId: string; registrationJson: unknown; label?: string },
    backup?: string,
  ) {
    return requestJson<{ registered?: boolean; credentialId?: string; passkeyCount?: number }>(
      serverUrl,
      '/auth/passkey/register/verify',
      {
        method: 'POST',
        token,
        body: params,
        backupServerUrl: backup,
      },
    );
  },

  async getPasskeyLoginOptions(serverUrl: string, usernameOrHandle?: string, backup?: string) {
    const cleanHandle = usernameOrHandle?.trim();
    const res = await requestJson<{
      challengeId: string;
      options?: PublicKeyCredentialRequestOptionsJSON;
      optionsJson?: PublicKeyCredentialRequestOptionsJSON;
    }>(
      serverUrl,
      '/auth/passkey/login/options',
      {
        method: 'POST',
        body: cleanHandle ? { usernameOrHandle: cleanHandle } : {},
        backupServerUrl: backup,
      },
    );
    const optionsJson = res.optionsJson ?? res.options;
    if (!res.challengeId || !optionsJson?.challenge) {
      throw new Error('Server returned invalid passkey sign-in options');
    }
    return { challengeId: res.challengeId, optionsJson };
  },

  async verifyPasskeyLogin(
    serverUrl: string,
    params: {
      challengeId: string;
      assertionJson: unknown;
      deviceName: string;
      deviceType: DeviceType;
      publicKey: string;
    },
    backup?: string,
  ): Promise<AuthResult> {
    const res = await requestJson<Record<string, unknown>>(serverUrl, '/auth/passkey/login/verify', {
      method: 'POST',
      body: params,
      backupServerUrl: backup,
    });
    return parseAuthResult(res);
  },

  async requestDataDeletion(
    serverUrl: string,
    token: string,
    params: {
      scope: 'HISTORY_ONLY' | 'FULL_ACCOUNT';
      confirmUsername?: string;
      reason?: string;
      feedback?: string;
    },
    backup?: string,
  ): Promise<DataDeletionResult> {
    return requestJson(serverUrl, '/auth/delete-request', {
      method: 'POST',
      token,
      body: params,
      backupServerUrl: backup,
    });
  },

  async renameDevice(serverUrl: string, token: string, deviceId: string, deviceName: string, backup?: string) {
    await requestJson(serverUrl, `/devices/${encodeURIComponent(deviceId)}`, {
      method: 'PATCH',
      token,
      body: { deviceName },
      backupServerUrl: backup,
    });
  },

  async revokeDevice(serverUrl: string, token: string, deviceId: string, backup?: string) {
    await requestJson(serverUrl, `/devices/${encodeURIComponent(deviceId)}/revoke`, {
      method: 'POST',
      token,
      body: {},
      backupServerUrl: backup,
    });
  },

  async deleteDevice(serverUrl: string, token: string, deviceId: string, backup?: string) {
    await requestJson(serverUrl, `/devices/${encodeURIComponent(deviceId)}`, {
      method: 'DELETE',
      token,
      backupServerUrl: backup,
    });
  },

  async claimTvPair(serverUrl: string, token: string, pairToken: string, tvName?: string, backup?: string) {
    await requestJson(serverUrl, '/devices/tv-pair/claim', {
      method: 'POST',
      token,
      body: tvName ? { pairToken, tvName } : { pairToken },
      backupServerUrl: backup,
    });
  },

  async shareDeviceWithUser(
    serverUrl: string,
    token: string,
    deviceId: string,
    usernameOrCode: string,
    backup?: string,
  ): Promise<SharedDeviceMember[]> {
    const res = await requestJson<{ members: SharedDeviceMember[] }>(
      serverUrl,
      `/devices/${encodeURIComponent(deviceId)}/share`,
      {
        method: 'POST',
        token,
        body: { usernameOrCode },
        backupServerUrl: backup,
      },
    );
    return res.members || [];
  },

  async getDeviceSharedMembers(
    serverUrl: string,
    token: string,
    deviceId: string,
    backup?: string,
  ): Promise<SharedDeviceMember[]> {
    const res = await requestJson<{ members: SharedDeviceMember[] }>(
      serverUrl,
      `/devices/${encodeURIComponent(deviceId)}/shared`,
      { token, backupServerUrl: backup },
    );
    return res.members || [];
  },

  async removeDeviceSharedMember(
    serverUrl: string,
    token: string,
    deviceId: string,
    targetUserId: string,
    backup?: string,
  ) {
    await requestJson(
      serverUrl,
      `/devices/${encodeURIComponent(deviceId)}/shared/${encodeURIComponent(targetUserId)}`,
      { method: 'DELETE', token, backupServerUrl: backup },
    );
  },

  async getContacts(serverUrl: string, token: string, backup?: string): Promise<TrustedContact[]> {
    const res = await requestJson<{ contacts: Record<string, unknown>[] }>(serverUrl, '/contacts', {
      token,
      backupServerUrl: backup,
    });
    return (res.contacts || []).map(parseContact);
  },

  async sendContactRequest(serverUrl: string, token: string, query: string, backup?: string): Promise<TrustedContact> {
    const res = await requestJson<{ contact: Record<string, unknown> }>(serverUrl, '/contacts/request', {
      method: 'POST',
      token,
      body: { query },
      backupServerUrl: backup,
    });
    return parseContact(res.contact);
  },

  async acceptContact(serverUrl: string, token: string, contactId: string, backup?: string) {
    await requestJson(serverUrl, `/contacts/${encodeURIComponent(contactId)}/accept`, {
      method: 'POST',
      token,
      body: {},
      backupServerUrl: backup,
    });
  },

  async rejectContact(serverUrl: string, token: string, contactId: string, backup?: string) {
    await requestJson(serverUrl, `/contacts/${encodeURIComponent(contactId)}/reject`, {
      method: 'POST',
      token,
      body: {},
      backupServerUrl: backup,
    });
  },

  async patchContact(
    serverUrl: string,
    token: string,
    contactId: string,
    patch: { nickname?: string; isFavourite?: boolean; permission?: TransferPermission },
    backup?: string,
  ) {
    const body: Record<string, unknown> = {};
    if (patch.nickname !== undefined) body.nickname = patch.nickname;
    if (patch.isFavourite !== undefined) body.isFavourite = patch.isFavourite;
    if (patch.permission !== undefined) body.transferPermission = patch.permission;
    await requestJson(serverUrl, `/contacts/${encodeURIComponent(contactId)}`, {
      method: 'PATCH',
      token,
      body,
      backupServerUrl: backup,
    });
  },

  async deleteContact(serverUrl: string, token: string, contactId: string, backup?: string) {
    await requestJson(serverUrl, `/contacts/${encodeURIComponent(contactId)}`, {
      method: 'DELETE',
      token,
      backupServerUrl: backup,
    });
  },

  async getGroups(serverUrl: string, token: string, backup?: string): Promise<TrustGroup[]> {
    const res = await requestJson<{ groups: Record<string, unknown>[] }>(serverUrl, '/groups', {
      token,
      backupServerUrl: backup,
    });
    return (res.groups || []).map(parseGroup);
  },

  async createGroup(
    serverUrl: string,
    token: string,
    params: { name: string; description: string; memberUserIds: string[] },
    backup?: string,
  ): Promise<TrustGroup> {
    const res = await requestJson<{ group: Record<string, unknown> }>(serverUrl, '/groups', {
      method: 'POST',
      token,
      body: params,
      backupServerUrl: backup,
    });
    return parseGroup(res.group);
  },

  async renameGroup(serverUrl: string, token: string, groupId: string, name: string, backup?: string) {
    await requestJson(serverUrl, `/groups/${encodeURIComponent(groupId)}`, {
      method: 'PATCH',
      token,
      body: { name },
      backupServerUrl: backup,
    });
  },

  async addGroupMember(serverUrl: string, token: string, groupId: string, userId: string, backup?: string): Promise<TrustGroup> {
    const res = await requestJson<{ group: Record<string, unknown> }>(
      serverUrl,
      `/groups/${encodeURIComponent(groupId)}/members`,
      { method: 'POST', token, body: { userId }, backupServerUrl: backup },
    );
    return parseGroup(res.group);
  },

  async removeGroupMember(serverUrl: string, token: string, groupId: string, userId: string, backup?: string) {
    await requestJson(
      serverUrl,
      `/groups/${encodeURIComponent(groupId)}/members/${encodeURIComponent(userId)}`,
      { method: 'DELETE', token, backupServerUrl: backup },
    );
  },

  async getHistory(serverUrl: string, token: string, backup?: string): Promise<TransferHistoryItem[]> {
    const res = await requestJson<{ history: Record<string, unknown>[] }>(
      serverUrl,
      '/transfers/history?limit=100',
      { token, backupServerUrl: backup },
    );
    return (res.history || []).map(parseHistoryItem);
  },

  async recordHistory(
    serverUrl: string,
    token: string,
    entry: {
      transferId: string;
      senderDeviceId: string;
      receiverDeviceId: string;
      quickToken?: string;
      fileName: string;
      fileSizeBytes: number;
      sha256Hash: string;
      transferPath: TransferPath;
      status: 'COMPLETED' | 'FAILED' | 'CANCELLED';
      sha256Verified: boolean;
    },
    backup?: string,
  ) {
    await requestJson(serverUrl, '/transfers/history', {
      method: 'POST',
      token,
      body: entry,
      backupServerUrl: backup,
    });
  },

  async getNotifications(serverUrl: string, token: string, backup?: string): Promise<AppNotification[]> {
    const res = await requestJson<{ notifications: Record<string, unknown>[] }>(serverUrl, '/notifications', {
      token,
      backupServerUrl: backup,
    });
    return (res.notifications || []).map(parseNotification);
  },

  async markAllNotificationsRead(serverUrl: string, token: string, backup?: string) {
    await requestJson(serverUrl, '/notifications/read-all', {
      method: 'POST',
      token,
      body: {},
      backupServerUrl: backup,
    });
  },

  async createQuickDropSession(
    serverUrl: string,
    token: string,
    opts?: { role?: 'receive' | 'send'; fileSummary?: Array<{ name: string; sizeBytes: number }> },
    backup?: string,
  ): Promise<QuickDropSession> {
    return requestJson(serverUrl, '/transfers/quick-session', {
      method: 'POST',
      token,
      body: opts || {},
      backupServerUrl: backup,
    });
  },

  async resolveQuickDropSession(
    serverUrl: string,
    token: string,
    quickToken: string,
    backup?: string,
  ): Promise<QuickDropPeer> {
    return requestJson(serverUrl, `/transfers/quick-session/${encodeURIComponent(quickToken)}`, {
      token,
      backupServerUrl: backup,
    });
  },

  async getIceServers(serverUrl: string, token: string, backup?: string): Promise<IceServerSpec[]> {
    const res = await requestJson<{ iceServers: IceServerSpec[] }>(serverUrl, '/ice-servers', {
      token,
      backupServerUrl: backup,
    });
    return res.iceServers || [];
  },
};

export interface PublicKeyCredentialCreationOptionsJSON {
  challenge: string;
  rp: { name: string; id: string };
  user: { id: string; name: string; displayName: string };
  pubKeyCredParams: Array<{ type: 'public-key'; alg: number }>;
  timeout?: number;
  authenticatorSelection?: AuthenticatorSelectionCriteria;
  excludeCredentials?: Array<{ id: string; type: 'public-key' }>;
}

export interface PublicKeyCredentialRequestOptionsJSON {
  challenge: string;
  rpId: string;
  timeout?: number;
  allowCredentials?: Array<{ id: string; type: 'public-key' }>;
  userVerification?: UserVerificationRequirement;
}
