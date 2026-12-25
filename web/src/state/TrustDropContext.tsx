import React, { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from 'react';
import {
  ActiveTransfer,
  AppNotification,
  AuthResult,
  DataDeletionResult,
  DeviceLinkStartInfo,
  DeviceType,
  IncomingTransferRequest,
  QuickDropPeer,
  QuickDropSession,
  RecoveryStatusInfo,
  ThemeMode,
  TransferHistoryItem,
  TransferPath,
  TransferPermission,
  TrustDropSettings,
  TrustGroup,
  TrustedContact,
  UserDevice,
  UserProfile,
} from '../types/trustdrop';
import {
  ApiError,
  DEFAULT_BACKEND_URL,
  DEFAULT_BACKUP_BACKEND_URL,
  TrustDropApi,
  normalizeServerUrl,
  wsEndpoint,
} from '../lib/apiClient';
import {
  base64ToBytes,
  bytesToBase64Export,
  computeFileSha256,
  formatBytes,
  formatEta,
  formatSpeed,
  getOrCreateDeviceKeyPair,
} from '../lib/crypto';
import { consumeGoogleRedirectResult, signInWithGoogleWeb } from '../lib/firebase';
import {
  EphemeralKeyPair,
  decryptChunkAesGcm,
  deriveSharedAesGcmKey,
  encryptChunkAesGcm,
  generateEphemeralX25519,
  randomSaltB64,
} from '../lib/e2ee';
import {
  FLOW_CONTROL,
  WebRtcSession,
  receiveFileOverWebRtc,
  sendFileOverWebRtc,
  sendFileOverWsRelay,
} from '../lib/transferEngine';
import { createSHA256 } from 'hash-wasm';

const STORAGE_KEY = 'trustdrop_web_session_v1';
const SETTINGS_KEY = 'trustdrop_web_settings_v1';
const GUEST_KEY = 'trustdrop_guest_session_v1';

interface PersistedAuth {
  serverUrl: string;
  backupServerUrl: string;
  token: string;
  refreshToken?: string;
  userId: string;
  deviceId: string;
  username: string;
  displayName: string;
  inviteCode: string;
  createdAt: string;
  linkedGoogleEmail?: string | null;
  savedRecoveryKey?: string | null;
}

const DEFAULT_SETTINGS: TrustDropSettings = {
  themeMode: 'DARK',
  liquidGlassEnabled: true,
  reduceBlur: false,
  preferLanDirect: true,
  allowTurnFallback: true,
  autoVerifySha256: true,
  autoAcceptOwnDevices: true,
  notificationsEnabled: true,
  fcmPushEnabled: true,
  alwaysReadyEnabled: false,
  defaultPermission: 'ASK_EVERY_TIME',
  saveDirectory: 'Downloads/TrustDrop',
};

function loadSettings(): TrustDropSettings {
  try {
    const raw = localStorage.getItem(SETTINGS_KEY);
    if (!raw) return DEFAULT_SETTINGS;
    return { ...DEFAULT_SETTINGS, ...JSON.parse(raw) };
  } catch {
    return DEFAULT_SETTINGS;
  }
}

function isJwtExpiringSoon(token: string, skewSeconds = 45): boolean {
  try {
    const parts = token.split('.');
    if (parts.length < 2) return true;
    const b64 = parts[1].replace(/-/g, '+').replace(/_/g, '/');
    const padded = b64 + '='.repeat((4 - (b64.length % 4)) % 4);
    const payload = JSON.parse(atob(padded)) as { exp?: number };
    if (typeof payload.exp !== 'number') return false;
    return payload.exp * 1000 <= Date.now() + skewSeconds * 1000;
  } catch {
    return false;
  }
}

function healRealtimeEndpoints(parsed: PersistedAuth): PersistedAuth {
  const cur = (parsed.serverUrl || '').trim().replace(/\/+$/, '');
  const def = DEFAULT_BACKEND_URL.trim().replace(/\/+$/, '');
  if ((!cur || cur.includes('.vercel.app')) && def && !def.includes('.vercel.app')) {
    return {
      ...parsed,
      serverUrl: def,
      backupServerUrl: parsed.backupServerUrl || (cur.includes('.vercel.app') ? cur : DEFAULT_BACKUP_BACKEND_URL),
    };
  }
  return parsed;
}

function loadAuth(): PersistedAuth | null {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as PersistedAuth;
    if (!parsed?.token || !parsed?.deviceId) return null;
    const healed = healRealtimeEndpoints(parsed);
    if (healed !== parsed) {
      localStorage.setItem(STORAGE_KEY, JSON.stringify(healed));
    }
    return healed;
  } catch {
    return null;
  }
}

function loadGuestAuth(): PersistedAuth | null {
  try {
    const raw = sessionStorage.getItem(GUEST_KEY);
    if (!raw) return null;
    const parsed = JSON.parse(raw) as PersistedAuth;
    return parsed?.token && parsed?.deviceId ? healRealtimeEndpoints(parsed) : null;
  } catch {
    return null;
  }
}

function defaultDeviceMeta(): { deviceName: string; deviceType: DeviceType } {
  const ua = navigator.userAgent;
  const browser = ua.includes('Firefox')
    ? 'Firefox'
    : ua.includes('Edg/')
      ? 'Edge'
      : ua.includes('Chrome')
        ? 'Chrome'
        : ua.includes('Safari')
          ? 'Safari'
          : 'Browser';
  const os = ua.includes('Linux')
    ? 'Linux'
    : ua.includes('Mac')
      ? 'macOS'
      : ua.includes('Win')
        ? 'Windows'
        : ua.includes('Android')
          ? 'Android'
          : 'Web';
  return { deviceName: `${browser} on ${os}`, deviceType: 'WEB' };
}

function b64UrlToArrayBuffer(b64u: string): ArrayBuffer {
  const b64 = b64u.replace(/-/g, '+').replace(/_/g, '/') + '='.repeat((4 - (b64u.length % 4)) % 4);
  const bytes = base64ToBytes(b64);
  const copy = new ArrayBuffer(bytes.byteLength);
  new Uint8Array(copy).set(bytes);
  return copy;
}

function formatWebAuthnError(err: unknown, fallback: string): Error {
  if (err instanceof Error) {
    const name = err.name;
    if (name === 'NotAllowedError') {
      return new Error('Passkey prompt was cancelled or timed out');
    }
    if (name === 'SecurityError') {
      return new Error('Passkeys require HTTPS or http://localhost (WebAuthn is blocked on plain HTTP IP addresses)');
    }
    if (name === 'InvalidStateError') {
      return new Error('A passkey for this account is already registered on this authenticator');
    }
    if (name === 'AbortError') {
      return new Error('Passkey request was aborted');
    }
    return err;
  }
  return new Error(String(err || fallback));
}

function arrayBufferToB64Url(buf: ArrayBuffer | null): string {
  if (!buf) return '';
  return bytesToBase64Export(new Uint8Array(buf))
    .replace(/\+/g, '-')
    .replace(/\//g, '_')
    .replace(/=+$/g, '');
}

interface ContextValue {
  auth: PersistedAuth | null;
  guestAuth: PersistedAuth | null;
  isSignedIn: boolean;
  isGuestActive: boolean;
  settings: TrustDropSettings;
  resolvedTheme: 'dark' | 'light';
  wsConnected: boolean;
  fcmActiveOnServer: boolean;
  isInitialLoading: boolean;
  isRefreshing: boolean;
  busyAuth: boolean;
  toast: string | null;
  deletionCancelledInfo: { previousDate?: string } | null;
  dismissDeletionCancelledInfo: () => void;

  userProfile: UserProfile;
  devices: UserDevice[];
  contacts: TrustedContact[];
  groups: TrustGroup[];
  activeTransfers: ActiveTransfer[];
  history: TransferHistoryItem[];
  notifications: AppNotification[];
  incomingRequests: IncomingTransferRequest[];
  recoveryStatus: RecoveryStatusInfo;
  quickSession: QuickDropSession | null;
  deviceLinkInfo: DeviceLinkStartInfo | null;
  deviceLinkError: string | null;
  transferViewTrigger: number;

  showToast: (msg: string) => void;
  updateSettings: (patch: Partial<TrustDropSettings>) => void;
  setServerUrls: (primary: string, backup: string) => void;
  suggestUsername: () => Promise<string>;
  checkUsername: (username: string) => Promise<{ valid: boolean; available: boolean; reason?: string }>;
  registerAccount: (username: string, displayName: string, deviceName?: string) => Promise<void>;
  signInWithGoogle: (deviceName?: string) => Promise<void>;
  linkGoogleAccount: (mergeExisting?: boolean) => Promise<void>;
  recoverWithKey: (usernameOrHandle: string, recoveryKey: string, deviceName?: string) => Promise<void>;
  startDeviceLink: (deviceName?: string) => Promise<void>;
  cancelDeviceLink: () => void;
  approveDeviceLink: (codeOrPayload: string) => Promise<void>;
  registerPasskey: () => Promise<void>;
  signInWithPasskey: (usernameOrHandle?: string, deviceName?: string) => Promise<void>;
  rotateRecoveryKey: () => Promise<string>;
  rotateInviteCode: () => Promise<void>;
  updateProfile: (patch: { username?: string; displayName?: string }) => Promise<void>;
  signOut: () => Promise<void>;
  requestDataDeletion: (params: {
    scope: 'HISTORY_ONLY' | 'FULL_ACCOUNT';
    confirmUsername?: string;
    reason?: string;
    feedback?: string;
  }) => Promise<DataDeletionResult>;
  finalizeAccountDeletionSignOut: () => void;

  refreshAll: (manual?: boolean) => Promise<void>;
  renameDevice: (deviceId: string, name: string) => Promise<void>;
  revokeDevice: (deviceId: string) => Promise<void>;
  deleteDevice: (deviceId: string) => Promise<void>;
  claimTvPair: (pairToken: string, tvName?: string) => Promise<void>;

  sendContactRequest: (query: string) => Promise<void>;
  acceptContact: (contactId: string) => Promise<void>;
  rejectContact: (contactId: string) => Promise<void>;
  patchContact: (
    contactId: string,
    patch: { nickname?: string; isFavourite?: boolean; permission?: TransferPermission },
  ) => Promise<void>;
  deleteContact: (contactId: string) => Promise<void>;

  createGroup: (name: string, description: string, memberUserIds: string[]) => Promise<void>;
  renameGroup: (groupId: string, name: string) => Promise<void>;
  addGroupMember: (groupId: string, userId: string) => Promise<void>;
  removeGroupMember: (groupId: string, userId: string) => Promise<void>;
  markAllNotificationsRead: () => Promise<void>;

  ensureGuestQuickSession: () => Promise<PersistedAuth>;
  generateQuickDropSession: (opts?: {
    role?: 'receive' | 'send';
    fileSummary?: Array<{ name: string; sizeBytes: number }>;
  }) => Promise<QuickDropSession>;
  createQuickSendSession: (files: File[]) => Promise<QuickDropSession>;
  requestQuickSendDownload: (peer: QuickDropPeer) => Promise<void>;
  resolveQuickDropSession: (tokenOrUrl: string) => Promise<QuickDropPeer>;
  sendFilesToDevice: (
    target: { deviceId: string; deviceName: string; peerName: string; peerUsername: string; quickToken?: string },
    files: File[],
  ) => Promise<void>;
  sendFilesToGroup: (group: TrustGroup, files: File[]) => Promise<void>;
  acceptIncomingTransfer: (req: IncomingTransferRequest) => Promise<void>;
  rejectIncomingTransfer: (req: IncomingTransferRequest) => void;
  togglePauseTransfer: (transferId: string) => void;
  cancelTransfer: (transferId: string) => void;
}

const TrustDropContext = createContext<ContextValue | null>(null);

export const TrustDropProvider: React.FC<{ children: React.ReactNode }> = ({ children }) => {
  const [settings, setSettings] = useState<TrustDropSettings>(loadSettings);
  const [auth, setAuth] = useState<PersistedAuth | null>(loadAuth);
  const [guestAuth, setGuestAuth] = useState<PersistedAuth | null>(loadGuestAuth);

  const [wsConnected, setWsConnected] = useState(false);
  const [fcmActiveOnServer, setFcmActiveOnServer] = useState(false);
  const [isInitialLoading, setIsInitialLoading] = useState(Boolean(loadAuth()));
  const [isRefreshing, setIsRefreshing] = useState(false);
  const [busyAuth, setBusyAuth] = useState(false);
  const [toast, setToast] = useState<string | null>(null);
  const [deletionCancelledInfo, setDeletionCancelledInfo] = useState<{ previousDate?: string } | null>(null);

  const [devices, setDevices] = useState<UserDevice[]>([]);
  const [contacts, setContacts] = useState<TrustedContact[]>([]);
  const [groups, setGroups] = useState<TrustGroup[]>([]);
  const [activeTransfers, setActiveTransfers] = useState<ActiveTransfer[]>([]);
  const [history, setHistory] = useState<TransferHistoryItem[]>([]);
  const [notifications, setNotifications] = useState<AppNotification[]>([]);
  const [incomingRequests, setIncomingRequests] = useState<IncomingTransferRequest[]>([]);
  const [recoveryStatus, setRecoveryStatus] = useState<RecoveryStatusInfo>({
    hasRecoveryKey: false,
    passkeyCount: 0,
    googleEmail: null,
  });
  const [quickSession, setQuickSession] = useState<QuickDropSession | null>(null);
  const [deviceLinkInfo, setDeviceLinkInfo] = useState<DeviceLinkStartInfo | null>(null);
  const [deviceLinkError, setDeviceLinkError] = useState<string | null>(null);
  const [transferViewTrigger, setTransferViewTrigger] = useState(0);

  const [systemDark, setSystemDark] = useState(
    () => window.matchMedia?.('(prefers-color-scheme: dark)').matches ?? true,
  );

  const activeSession = auth || guestAuth;
  const activeSessionRef = useRef(activeSession);
  activeSessionRef.current = activeSession;
  const settingsRef = useRef(settings);
  settingsRef.current = settings;
  const contactsRef = useRef(contacts);
  contactsRef.current = contacts;
  const devicesRef = useRef(devices);
  devicesRef.current = devices;

  const wsRef = useRef<WebSocket | null>(null);
  const rtcSessionsRef = useRef<Map<string, WebRtcSession>>(new Map());
  const transferControlRef = useRef<Map<string, { paused: boolean; cancelled: boolean; targetDeviceId: string }>>(new Map());
  const pendingAcceptRef = useRef<Map<string, (accepted: { ok: boolean; lanIps?: string[]; lanPort?: number; lanToken?: string }) => void>>(new Map());
  const wsChunkAckHandlersRef = useRef<Map<string, (chunkIndex: number, totalBytesAcked?: number) => void>>(new Map());
  const pendingOffersRef = useRef<Map<string, IncomingTransferRequest>>(new Map());
  const stagedQuickSendRef = useRef<Map<string, File[]>>(new Map());
  const e2eeSessionsRef = useRef<
    Map<string, { localKp?: EphemeralKeyPair; aesKey?: CryptoKey; saltB64?: string; pending?: Promise<void> }>
  >(new Map());
  const wsRelayRxRef = useRef<
    Map<
      string,
      {
        fileName: string;
        totalBytes: number;
        chunks: Map<number, Uint8Array>;
        receivedBytes: number;
        totalChunks: number;
        senderName: string;
        senderUsername: string;
        deviceId: string;
        deviceName: string;
        sha256Expected: string;
        startedAt: number;
        lastUiEmitAt: number;
        chunksSinceAck: number;
        bytesSinceAck: number;
      }
    >
  >(new Map());
  const linkPollTimerRef = useRef<number | null>(null);
  const toastTimerRef = useRef<number | null>(null);

  const showToast = useCallback((msg: string) => {
    setToast(msg);
    if (toastTimerRef.current) window.clearTimeout(toastTimerRef.current);
    toastTimerRef.current = window.setTimeout(() => setToast(null), 4200);
  }, []);

  useEffect(() => {
    const mq = window.matchMedia?.('(prefers-color-scheme: dark)');
    if (!mq) return;
    const onChange = () => setSystemDark(mq.matches);
    mq.addEventListener('change', onChange);
    return () => mq.removeEventListener('change', onChange);
  }, []);

  const resolvedTheme: 'dark' | 'light' =
    settings.themeMode === 'SYSTEM'
      ? systemDark
        ? 'dark'
        : 'light'
      : settings.themeMode === 'LIGHT'
        ? 'light'
        : 'dark';

  useEffect(() => {
    document.documentElement.setAttribute('data-theme', resolvedTheme);
    document.body.classList.toggle('td-reduce-blur', settings.reduceBlur || !settings.liquidGlassEnabled);
  }, [resolvedTheme, settings.reduceBlur, settings.liquidGlassEnabled]);

  const updateSettings = useCallback((patch: Partial<TrustDropSettings>) => {
    setSettings((prev) => {
      const next = { ...prev, ...patch };
      localStorage.setItem(SETTINGS_KEY, JSON.stringify(next));
      if (patch.notificationsEnabled && typeof Notification !== 'undefined' && Notification.permission === 'default') {
        Notification.requestPermission().catch(() => {});
      }
      return next;
    });
  }, []);

  const persistPrimaryAuth = useCallback((res: AuthResult, isGuest = false) => {
    const currentServer = activeSessionRef.current?.serverUrl || DEFAULT_BACKEND_URL;
    const currentBackup = activeSessionRef.current?.backupServerUrl || DEFAULT_BACKUP_BACKEND_URL;
    const next: PersistedAuth = {
      serverUrl: currentServer,
      backupServerUrl: currentBackup,
      token: res.token,
      refreshToken: res.refreshToken,
      userId: res.user.userId,
      deviceId: res.device.deviceId,
      username: res.user.username,
      displayName: res.user.displayName,
      inviteCode: res.user.inviteCode,
      createdAt: res.user.createdAt,
      linkedGoogleEmail: res.googleEmail ?? null,
      savedRecoveryKey: res.recoveryKey ?? null,
    };
    if (isGuest) {
      sessionStorage.setItem(GUEST_KEY, JSON.stringify(next));
      setGuestAuth(next);
    } else {
      sessionStorage.removeItem(GUEST_KEY);
      setGuestAuth(null);
      localStorage.setItem(STORAGE_KEY, JSON.stringify(next));
      setAuth(next);
      if (res.deletionCancelledOnLogin) {
        setDeletionCancelledInfo({ previousDate: res.previousDeletionScheduledFor });
      }
    }
    return next;
  }, []);

  const setServerUrls = useCallback((primary: string, backup: string) => {
    const p = normalizeServerUrl(primary);
    const b = normalizeServerUrl(backup || DEFAULT_BACKUP_BACKEND_URL);
    setAuth((prev) => {
      if (!prev) return prev;
      const next = { ...prev, serverUrl: p, backupServerUrl: b };
      localStorage.setItem(STORAGE_KEY, JSON.stringify(next));
      return next;
    });
    showToast('Backend endpoints updated');
  }, [showToast]);

  const refreshPromiseRef = useRef<Promise<PersistedAuth> | null>(null);

  const refreshSessionToken = useCallback(async (sess: PersistedAuth): Promise<PersistedAuth> => {
    if (refreshPromiseRef.current) return refreshPromiseRef.current;
    if (!sess.refreshToken) {
      throw new ApiError(401, 'Session expired — please sign in again');
    }
    const task = (async () => {
      try {
        const refreshed = await TrustDropApi.refreshTokens(sess.serverUrl, sess.refreshToken!, sess.backupServerUrl);
        const updated: PersistedAuth = {
          ...sess,
          token: refreshed.token,
          refreshToken: refreshed.refreshToken,
        };
        if (activeSessionRef.current?.deviceId === sess.deviceId) {
          if (auth) {
            localStorage.setItem(STORAGE_KEY, JSON.stringify(updated));
            setAuth(updated);
          } else {
            sessionStorage.setItem(GUEST_KEY, JSON.stringify(updated));
            setGuestAuth(updated);
          }
          activeSessionRef.current = updated;
        }
        return updated;
      } catch (err) {
        const code = (err as { statusCode?: number })?.statusCode;
        if (code === 401 || code === 403) {
          if (auth) {
            localStorage.removeItem(STORAGE_KEY);
            setAuth(null);
          } else {
            sessionStorage.removeItem(GUEST_KEY);
            setGuestAuth(null);
          }
        }
        throw err;
      } finally {
        refreshPromiseRef.current = null;
      }
    })();
    refreshPromiseRef.current = task;
    return task;
  }, [auth]);

  const withValidToken = useCallback(
    async <T,>(fn: (session: PersistedAuth) => Promise<T>): Promise<T> => {
      const sess = activeSessionRef.current;
      if (!sess) throw new Error('Not signed in');
      try {
        return await fn(sess);
      } catch (err: unknown) {
        const status = (err as { statusCode?: number })?.statusCode;
        if (status === 401 && sess.refreshToken) {
          const updated = await refreshSessionToken(sess);
          return fn(updated);
        }
        throw err;
      }
    },
    [refreshSessionToken],
  );

  const sendSignaling = useCallback(
    (type: string, targetDeviceId: string, transferId: string, payload: Record<string, unknown> = {}) => {
      const ws = wsRef.current;
      if (!ws || ws.readyState !== WebSocket.OPEN) return false;
      ws.send(JSON.stringify({ type, targetDeviceId, transferId, payload }));
      return true;
    },
    [],
  );

  const refreshAll = useCallback(
    async (manual = false) => {
      const currentAuth = activeSessionRef.current;
      if (!currentAuth || !auth) return;
      if (manual) setIsRefreshing(true);
      try {
        const [me, contactList, groupList, histList, notifList, recStatus, health] = await Promise.all([
          withValidToken((s) => TrustDropApi.getMe(s.serverUrl, s.token, s.backupServerUrl)),
          withValidToken((s) => TrustDropApi.getContacts(s.serverUrl, s.token, s.backupServerUrl)),
          withValidToken((s) => TrustDropApi.getGroups(s.serverUrl, s.token, s.backupServerUrl)),
          withValidToken((s) => TrustDropApi.getHistory(s.serverUrl, s.token, s.backupServerUrl)),
          withValidToken((s) => TrustDropApi.getNotifications(s.serverUrl, s.token, s.backupServerUrl)),
          withValidToken((s) => TrustDropApi.getRecoveryStatus(s.serverUrl, s.token, s.backupServerUrl)).catch(
            () => ({ hasRecoveryKey: false, passkeyCount: 0, googleEmail: null }),
          ),
          TrustDropApi.checkHealth(currentAuth.serverUrl).catch(() => ({ ok: false, fcmConfigured: false })),
        ]);
        setDevices(me.devices);
        setContacts(contactList);
        setGroups(groupList);
        setHistory(histList);
        setNotifications(notifList);
        setRecoveryStatus(recStatus);
        setFcmActiveOnServer(health.fcmConfigured);
        setAuth((prev) => {
          if (!prev) return prev;
          const nextGoogleEmail = recStatus.googleEmail ?? prev.linkedGoogleEmail;
          if (
            prev.username === me.user.username &&
            prev.displayName === me.user.displayName &&
            prev.inviteCode === me.user.inviteCode &&
            prev.linkedGoogleEmail === nextGoogleEmail
          ) {
            return prev;
          }
          const next = {
            ...prev,
            username: me.user.username,
            displayName: me.user.displayName,
            inviteCode: me.user.inviteCode,
            linkedGoogleEmail: nextGoogleEmail,
          };
          localStorage.setItem(STORAGE_KEY, JSON.stringify(next));
          return next;
        });
      } catch (err) {
        if (manual) showToast((err as Error).message || 'Sync failed');
      } finally {
        setIsInitialLoading(false);
        if (manual) setIsRefreshing(false);
      }
    },
    [Boolean(auth), withValidToken, showToast],
  );
  const refreshAllRef = useRef(refreshAll);
  refreshAllRef.current = refreshAll;

  const upsertActiveTransfer = useCallback((item: ActiveTransfer) => {
    setActiveTransfers((prev) => {
      const idx = prev.findIndex((t) => t.transferId === item.transferId);
      if (idx === -1) return [item, ...prev];
      const copy = [...prev];
      copy[idx] = item;
      return copy;
    });
  }, []);

  const updateActiveProgress = useCallback(
    (transferId: string, patch: Partial<ActiveTransfer>) => {
      setActiveTransfers((prev) =>
        prev.map((t) => (t.transferId === transferId ? { ...t, ...patch } : t)),
      );
    },
    [],
  );

  const removeActiveTransferDelayed = useCallback((transferId: string) => {
    window.setTimeout(() => {
      setActiveTransfers((prev) => prev.filter((t) => t.transferId !== transferId));
    }, 3500);
  }, []);

  const startReceivingWebRtc = useCallback(
    async (req: IncomingTransferRequest) => {
      const sess = activeSessionRef.current;
      if (!sess) return;
      const transferId = req.requestId;
      const startedAt = Date.now();
      transferControlRef.current.set(transferId, {
        paused: false,
        cancelled: false,
        targetDeviceId: req.fromDeviceId,
      });

      upsertActiveTransfer({
        transferId,
        fileName: req.fileName,
        fileSizeLabel: req.fileSizeLabel,
        totalBytes: req.fileSizeBytes,
        transferredBytes: 0,
        progress: 0,
        speedLabel: 'Connecting...',
        etaLabel: '—',
        direction: 'RECEIVING',
        peerName: req.senderName,
        peerUsername: req.senderUsername,
        deviceId: req.fromDeviceId,
        deviceName: req.senderDeviceName,
        path: req.transferPath,
        state: 'TRANSFERRING',
        sha256Preview: req.sha256Expected.slice(0, 18),
      });
      setTransferViewTrigger((n) => n + 1);

      const iceServers = await withValidToken((s) =>
        TrustDropApi.getIceServers(s.serverUrl, s.token, s.backupServerUrl),
      ).catch(() => []);

      const rtc = new WebRtcSession(
        transferId,
        req.fromDeviceId,
        iceServers,
        settingsRef.current.allowTurnFallback,
        sendSignaling,
      );
      rtcSessionsRef.current.set(transferId, rtc);

      sendSignaling('transfer:accept', req.fromDeviceId, transferId, {});

      const opened = await rtc.awaitOpen(15_000);
      if (!opened) {
        rtc.close();
        rtcSessionsRef.current.delete(transferId);
        // Wait for possible WS relay completion handled elsewhere
        return;
      }

      const res = await receiveFileOverWebRtc({
        session: rtc,
        transferId,
        fileName: req.fileName,
        expectedSize: req.fileSizeBytes,
        sha256Expected: req.sha256Expected,
        autoVerifySha256: settingsRef.current.autoVerifySha256,
        isCancelled: () => Boolean(transferControlRef.current.get(transferId)?.cancelled),
        callbacks: {
          onProgress: (rx, total, path) => {
            const elapsedSec = Math.max(0.25, (Date.now() - startedAt) / 1000);
            const speed = rx / elapsedSec;
            updateActiveProgress(transferId, {
              transferredBytes: rx,
              progress: total > 0 ? rx / total : 1,
              speedLabel: formatSpeed(speed),
              etaLabel: formatEta(total - rx, speed),
              path,
            });
          },
          onStateChange: (state) => updateActiveProgress(transferId, { state }),
        },
      });

      rtc.close();
      rtcSessionsRef.current.delete(transferId);

      updateActiveProgress(transferId, {
        state: res.ok ? 'COMPLETED' : res.cancelled ? 'CANCELLED' : 'FAILED',
        progress: res.ok ? 1 : undefined,
      });
      removeActiveTransferDelayed(transferId);

      if (res.ok) {
        showToast(`Received ${req.fileName}${res.sha256Verified ? ' · SHA-256 verified' : ''}`);
        if (settingsRef.current.notificationsEnabled && typeof Notification !== 'undefined' && Notification.permission === 'granted') {
          new Notification('Transfer Received', { body: `${req.fileName} saved` });
        }
        refreshAll();
      } else if (!res.cancelled) {
        showToast(res.error || `Transfer failed: ${req.fileName}`);
      }
    },
    [
      withValidToken,
      sendSignaling,
      upsertActiveTransfer,
      updateActiveProgress,
      removeActiveTransferDelayed,
      showToast,
      refreshAll,
    ],
  );
  const startReceivingWebRtcRef = useRef(startReceivingWebRtc);
  startReceivingWebRtcRef.current = startReceivingWebRtc;

  // WebSocket signaling & 15s sync
  useEffect(() => {
    if (!activeSession) {
      wsRef.current?.close();
      wsRef.current = null;
      setWsConnected(false);
      return;
    }

    let closedByEffect = false;
    let reconnectTimer: number | null = null;
    let pingTimer: number | null = null;
    let forceRefreshNext = isJwtExpiringSoon(activeSession.token);
    let consecutiveFailures = 0;

    const connect = async () => {
      if (closedByEffect) return;
      let current = activeSessionRef.current;
      if (!current) return;

      if ((forceRefreshNext || isJwtExpiringSoon(current.token)) && current.refreshToken) {
        forceRefreshNext = false;
        try {
          current = await refreshSessionToken(current);
        } catch (err) {
          const status = (err as { statusCode?: number })?.statusCode;
          if (status === 401 || status === 403 || closedByEffect) return;
        }
      }
      if (closedByEffect) return;

      const url = `${wsEndpoint(current.serverUrl)}?token=${encodeURIComponent(current.token)}`;
      const ws = new WebSocket(url);
      wsRef.current = ws;
      let opened = false;

      ws.onopen = () => {
        opened = true;
        consecutiveFailures = 0;
        setWsConnected(true);
        pingTimer = window.setInterval(() => {
          if (ws.readyState === WebSocket.OPEN) {
            ws.send(JSON.stringify({ type: 'ping' }));
          }
        }, 25_000);
      };

      ws.onclose = (ev) => {
        setWsConnected(false);
        if (pingTimer) {
          window.clearInterval(pingTimer);
          pingTimer = null;
        }
        if (closedByEffect) return;
        if (ev.code === 4001 || ev.code === 4002 || (!opened && ev.code === 1006)) {
          forceRefreshNext = true;
        }
        const delayMs = Math.min(15_000, 1500 * Math.pow(2, Math.min(consecutiveFailures, 4)));
        consecutiveFailures += 1;
        reconnectTimer = window.setTimeout(() => {
          void connect();
        }, delayMs);
      };

      ws.onerror = () => {
        setWsConnected(false);
      };

      ws.onmessage = async (event) => {
        let msg: Record<string, unknown>;
        try {
          msg = JSON.parse(String(event.data));
        } catch {
          return;
        }
        const type = String(msg.type || '');
        const transferId = String(msg.transferId || '');
        const fromDeviceId = String(msg.fromDeviceId || '');
        const payload = (msg.payload || {}) as Record<string, unknown>;

        if (type === 'session:migrated') {
          forceRefreshNext = true;
          const sess = activeSessionRef.current;
          if (sess?.refreshToken) {
            refreshSessionToken(sess)
              .then(() => refreshAllRef.current())
              .catch(() => {});
          }
          return;
        }
        if (type === 'presence:update' || type === 'contacts:updated' || type === 'groups:updated' || type === 'profile:updated') {
          refreshAllRef.current();
          return;
        }
        if (type === 'device:revoked') {
          showToast('This device session was revoked');
          localStorage.removeItem(STORAGE_KEY);
          setAuth(null);
          return;
        }
        if (type === 'transfer:offer') {
          const senderUserId = String(msg.fromUserId || '');
          const contact = contactsRef.current.find((c) => c.userId === senderUserId);
          const isOwnDevice = devicesRef.current.some((d) => d.deviceId === fromDeviceId && !d.isRevoked);
          const req: IncomingTransferRequest = {
            requestId: transferId,
            fromDeviceId,
            fromUserId: senderUserId,
            senderName: contact?.nickname || contact?.displayName || String(payload.senderName || 'TrustDrop Peer'),
            senderUsername: contact?.username || String(payload.senderUsername || ''),
            senderDeviceName: String(payload.senderDeviceName || 'Device'),
            fileName: String(payload.fileName || 'file'),
            fileSizeBytes: Number(payload.fileSizeBytes || 0),
            fileSizeLabel: formatBytes(Number(payload.fileSizeBytes || 0)),
            sha256Expected: String(payload.sha256Expected || ''),
            transferPath: (payload.transferPath as TransferPath) || 'WEBRTC_P2P',
            quickToken: payload.quickToken ? String(payload.quickToken) : undefined,
            autoAcceptHint: Boolean(msg.autoAcceptHint),
          };

          const shouldAutoAccept =
            (isOwnDevice && settingsRef.current.autoAcceptOwnDevices) ||
            (contact?.permission === 'ALWAYS_ACCEPT') ||
            Boolean(msg.autoAcceptHint);

          pendingOffersRef.current.set(transferId, req);

          if (shouldAutoAccept) {
            showToast(`Receiving ${req.fileName} from ${req.senderName}`);
            startReceivingWebRtcRef.current(req);
          } else {
            setIncomingRequests((prev) => [req, ...prev.filter((r) => r.requestId !== req.requestId)]);
            if (settingsRef.current.notificationsEnabled && typeof Notification !== 'undefined' && Notification.permission === 'granted') {
              new Notification('Incoming TrustDrop File', { body: `${req.senderName} wants to send ${req.fileName}` });
            }
          }
          return;
        }

        if (type === 'transfer:accept') {
          const resolver = pendingAcceptRef.current.get(transferId);
          if (resolver) {
            pendingAcceptRef.current.delete(transferId);
            resolver({
              ok: true,
              lanIps: Array.isArray(payload.lanIps) ? payload.lanIps.map(String) : undefined,
              lanPort: payload.lanPort ? Number(payload.lanPort) : undefined,
              lanToken: payload.lanToken ? String(payload.lanToken) : undefined,
            });
          }
          return;
        }

        if (type === 'transfer:key-exchange') {
          const remotePub = typeof payload.ecdhPubB64 === 'string' ? payload.ecdhPubB64 : '';
          const saltB64 = typeof payload.saltB64 === 'string' ? payload.saltB64 : '';
          if (remotePub && saltB64 && transferId) {
            const deriveTask = (async () => {
              let entry = e2eeSessionsRef.current.get(transferId);
              if (!entry?.localKp) {
                const kp = await generateEphemeralX25519();
                if (kp) {
                  entry = { ...(entry || {}), localKp: kp, saltB64 };
                  e2eeSessionsRef.current.set(transferId, entry);
                  sendSignaling('transfer:key-exchange', fromDeviceId, transferId, {
                    ecdhPubB64: kp.publicKeyRawB64,
                    saltB64,
                  });
                }
              }
              if (entry?.localKp) {
                const aesKey = await deriveSharedAesGcmKey(entry.localKp.privateKey, remotePub, saltB64).catch(
                  () => undefined,
                );
                if (aesKey) {
                  e2eeSessionsRef.current.set(transferId, { ...entry, aesKey, saltB64 });
                }
              }
            })();
            const prev = e2eeSessionsRef.current.get(transferId) || {};
            e2eeSessionsRef.current.set(transferId, { ...prev, pending: deriveTask });
            await deriveTask;
          }
          return;
        }

        if (type === 'transfer:p2p-endpoint') {
          if (payload.quickPull === true && typeof payload.quickToken === 'string') {
            const staged = stagedQuickSendRef.current.get(payload.quickToken);
            if (staged && staged.length > 0) {
              const peerName = String(msg.fromDisplayName || 'Quick Drop Peer');
              const peerUsername = String(msg.fromUsername || '');
              const deviceName = String(msg.fromDeviceName || 'Browser');
              showToast(`${peerName} connected — sending ${staged.length} file(s)…`);
              void sendFilesToDeviceRef.current(
                {
                  deviceId: fromDeviceId,
                  deviceName,
                  peerName,
                  peerUsername,
                  quickToken: payload.quickToken,
                },
                staged,
              );
            }
          }
          return;
        }

        if (type === 'transfer:reject') {
          const resolver = pendingAcceptRef.current.get(transferId);
          if (resolver) {
            pendingAcceptRef.current.delete(transferId);
            resolver({ ok: false });
          }
          showToast('Transfer declined by recipient');
          return;
        }

        if (type === 'rtc:sdp-offer') {
          const rtc = rtcSessionsRef.current.get(transferId);
          if (rtc && typeof payload.sdp === 'string') {
            await rtc.handleRemoteOffer(payload.sdp).catch(() => {});
          }
          return;
        }
        if (type === 'rtc:sdp-answer') {
          const rtc = rtcSessionsRef.current.get(transferId);
          if (rtc && typeof payload.sdp === 'string') {
            await rtc.handleRemoteAnswer(payload.sdp).catch(() => {});
          }
          return;
        }
        if (type === 'rtc:ice-candidate') {
          const rtc = rtcSessionsRef.current.get(transferId);
          if (rtc && typeof payload.candidate === 'string') {
            await rtc.addRemoteIce({
              candidate: payload.candidate,
              sdpMid: String(payload.sdpMid || ''),
              sdpMLineIndex: Number(payload.sdpMLineIndex || 0),
            });
          }
          return;
        }
        if (type === 'transfer:chunk-ack' || type === 'transfer:ack') {
          const handler = wsChunkAckHandlersRef.current.get(transferId);
          if (handler) {
            const chunkIndex = Number(payload.chunkIndex ?? payload.index ?? -1);
            const totalBytesAcked =
              payload.totalBytesAcked !== undefined ? Number(payload.totalBytesAcked) : undefined;
            handler(chunkIndex, Number.isFinite(totalBytesAcked) ? totalBytesAcked : undefined);
          }
          return;
        }
        if (type === 'transfer:chunk') {
          let rx = wsRelayRxRef.current.get(transferId);
          if (!rx) {
            const active = activeSessionRef.current;
            if (!active) return;
            // Cancel any pending WebRTC handshake since sender switched to WS relay
            const pendingRtc = rtcSessionsRef.current.get(transferId);
            if (pendingRtc) {
              pendingRtc.close();
              rtcSessionsRef.current.delete(transferId);
            }
            const offer = pendingOffersRef.current.get(transferId);
            const fileName = String(payload.fileName || offer?.fileName || `drop_${transferId}.bin`);
            const totalBytes = Number(payload.fileSizeBytes || offer?.fileSizeBytes || 0);
            const senderName = offer?.senderName || 'Peer';
            const senderUsername = offer?.senderUsername || '';
            const deviceName = offer?.senderDeviceName || fromDeviceId;
            rx = {
              fileName,
              totalBytes,
              chunks: new Map(),
              receivedBytes: 0,
              totalChunks: Number(payload.totalChunks || 1),
              senderName,
              senderUsername,
              deviceId: fromDeviceId,
              deviceName,
              sha256Expected: offer?.sha256Expected || '',
              startedAt: Date.now(),
              lastUiEmitAt: 0,
              chunksSinceAck: 0,
              bytesSinceAck: 0,
            };
            wsRelayRxRef.current.set(transferId, rx);
            upsertActiveTransfer({
              transferId,
              fileName,
              fileSizeLabel: formatBytes(totalBytes),
              totalBytes,
              transferredBytes: 0,
              progress: 0,
              speedLabel: 'Relay',
              etaLabel: '—',
              direction: 'RECEIVING',
              peerName: senderName,
              peerUsername: senderUsername,
              deviceId: fromDeviceId,
              deviceName,
              path: 'TURN_RELAY',
              state: 'TRANSFERRING',
              sha256Preview: (offer?.sha256Expected || '').slice(0, 18),
            });
          }
          const idx = Number(payload.index || 0);
          let bytes: Uint8Array;
          if (typeof payload.cipherB64 === 'string' && typeof payload.ivB64 === 'string') {
            await e2eeSessionsRef.current.get(transferId)?.pending;
            const aesKey = e2eeSessionsRef.current.get(transferId)?.aesKey;
            if (!aesKey) return;
            bytes = await decryptChunkAesGcm(
              aesKey,
              payload.cipherB64,
              payload.ivB64,
              typeof payload.authTagB64 === 'string' ? payload.authTagB64 : undefined,
            ).catch(() => new Uint8Array(0));
          } else {
            bytes = base64ToBytes(String(payload.dataB64 || ''));
          }
          if (!rx.chunks.has(idx)) {
            rx.chunks.set(idx, bytes);
            rx.receivedBytes += bytes.length;
            rx.chunksSinceAck += 1;
            rx.bytesSinceAck += bytes.length;
          }
          rx.totalChunks = Number(payload.totalChunks || rx.totalChunks);
          const nowMs = Date.now();
          if (nowMs - rx.lastUiEmitAt >= 80 || rx.chunks.size >= rx.totalChunks) {
            rx.lastUiEmitAt = nowMs;
            const elapsedSec = Math.max(0.25, (nowMs - rx.startedAt) / 1000);
            const speed = rx.receivedBytes / elapsedSec;
            const totalKnown = rx.totalBytes > 0 ? rx.totalBytes : rx.receivedBytes;
            const progress = rx.totalChunks > 0 ? Math.min(1, rx.chunks.size / rx.totalChunks) : 0;
            updateActiveProgress(transferId, {
              transferredBytes: rx.receivedBytes,
              progress,
              speedLabel: formatSpeed(speed),
              etaLabel: formatEta(Math.max(0, totalKnown - rx.receivedBytes), speed),
              path: 'TURN_RELAY',
              state: 'TRANSFERRING',
            });
          }
          const isFinalChunk = rx.chunks.size >= rx.totalChunks || idx >= rx.totalChunks - 1;
          if (
            rx.chunksSinceAck >= FLOW_CONTROL.ACK_INTERVAL_CHUNKS ||
            rx.bytesSinceAck >= FLOW_CONTROL.ACK_INTERVAL_BYTES ||
            isFinalChunk
          ) {
            rx.chunksSinceAck = 0;
            rx.bytesSinceAck = 0;
            sendSignaling('transfer:chunk-ack', fromDeviceId, transferId, {
              index: idx,
              chunkIndex: idx,
              totalBytesAcked: rx.receivedBytes,
            });
          }
          return;
        }
        if (type === 'transfer:complete') {
          pendingOffersRef.current.delete(transferId);
          const rx = wsRelayRxRef.current.get(transferId);
          if (rx) {
            wsRelayRxRef.current.delete(transferId);
            updateActiveProgress(transferId, { state: 'VERIFYING', progress: 1 });
            const ordered: BlobPart[] = [];
            const hasher = await createSHA256();
            hasher.init();
            for (let i = 0; i < rx.totalChunks; i++) {
              const part = rx.chunks.get(i);
              if (part) {
                hasher.update(part);
                ordered.push(part as unknown as BlobPart);
              }
            }
            const shaHex = `sha256:${hasher.digest('hex')}`;
            const expectedClean = String(payload.sha256Hash || rx.sha256Expected || '').trim().toLowerCase();
            const verified =
              !settingsRef.current.autoVerifySha256 ||
              !expectedClean.startsWith('sha256:') ||
              shaHex === expectedClean;
            const finalName = String(payload.fileName || rx.fileName);
            e2eeSessionsRef.current.delete(transferId);
            if (verified) {
              let savedViaStream = false;
              const picker = (
                window as unknown as {
                  showSaveFilePicker?: (opts?: { suggestedName?: string }) => Promise<{
                    createWritable: () => Promise<{ write: (data: BufferSource) => Promise<void>; close: () => Promise<void> }>;
                  }>;
                }
              ).showSaveFilePicker;
              if (picker && rx.receivedBytes > 32 * 1024 * 1024) {
                try {
                  const handle = await picker({ suggestedName: finalName });
                  const writable = await handle.createWritable();
                  for (const part of ordered) {
                    await writable.write(part as unknown as BufferSource);
                  }
                  await writable.close();
                  savedViaStream = true;
                } catch {
                  savedViaStream = false;
                }
              }
              if (!savedViaStream) {
                const blob = new Blob(ordered);
                const url = URL.createObjectURL(blob);
                const a = document.createElement('a');
                a.href = url;
                a.download = finalName;
                document.body.appendChild(a);
                a.click();
                a.remove();
                setTimeout(() => URL.revokeObjectURL(url), 10_000);
              }
            }
            updateActiveProgress(transferId, {
              state: verified ? 'COMPLETED' : 'FAILED',
              progress: verified ? 1 : undefined,
            });
            removeActiveTransferDelayed(transferId);
            showToast(verified ? `Received ${finalName} · SHA-256 verified` : `Checksum mismatch for ${finalName}`);
            if (verified && settingsRef.current.notificationsEnabled && typeof Notification !== 'undefined' && Notification.permission === 'granted') {
              new Notification('Transfer Received', { body: `${finalName} saved` });
            }
            refreshAllRef.current();
          }
          return;
        }
        if (type === 'transfer:pause' || type === 'transfer:resume') {
          const paused = type === 'transfer:pause';
          const ctrl = transferControlRef.current.get(transferId);
          if (ctrl) ctrl.paused = paused;
          updateActiveProgress(transferId, { state: paused ? 'PAUSED' : 'TRANSFERRING' });
          return;
        }
        if (type === 'transfer:cancel') {
          pendingOffersRef.current.delete(transferId);
          wsRelayRxRef.current.delete(transferId);
          const ctrl = transferControlRef.current.get(transferId);
          if (ctrl) ctrl.cancelled = true;
          updateActiveProgress(transferId, { state: 'CANCELLED' });
          removeActiveTransferDelayed(transferId);
        }
      };
    };

    void connect();
    return () => {
      closedByEffect = true;
      if (reconnectTimer) window.clearTimeout(reconnectTimer);
      if (pingTimer) window.clearInterval(pingTimer);
      wsRef.current?.close();
    };
  }, [activeSession?.deviceId, activeSession?.serverUrl, refreshSessionToken]);

  // 15s concurrent server sync while signed in
  useEffect(() => {
    if (!auth?.deviceId) return;
    refreshAllRef.current();
    const timer = window.setInterval(() => refreshAllRef.current(), 15_000);
    return () => window.clearInterval(timer);
  }, [auth?.deviceId]);

  const suggestUsername = useCallback(async () => {
    const base = activeSessionRef.current?.serverUrl || DEFAULT_BACKEND_URL;
    return TrustDropApi.suggestUsername(base, DEFAULT_BACKUP_BACKEND_URL);
  }, []);

  const checkUsername = useCallback(async (username: string) => {
    const base = activeSessionRef.current?.serverUrl || DEFAULT_BACKEND_URL;
    return TrustDropApi.checkUsername(base, username, DEFAULT_BACKUP_BACKEND_URL);
  }, []);

  const registerAccount = useCallback(
    async (username: string, displayName: string, deviceName?: string) => {
      setBusyAuth(true);
      try {
        const key = await getOrCreateDeviceKeyPair();
        const meta = defaultDeviceMeta();
        const res = await TrustDropApi.register(
          DEFAULT_BACKEND_URL,
          {
            username,
            displayName,
            deviceName: deviceName?.trim() || meta.deviceName,
            deviceType: meta.deviceType,
            publicKey: key.publicKeySpkiB64,
          },
          DEFAULT_BACKUP_BACKEND_URL,
        );
        persistPrimaryAuth(res);
        showToast('Account registered!');
      } finally {
        setBusyAuth(false);
      }
    },
    [persistPrimaryAuth, showToast],
  );

  const signInWithGoogle = useCallback(
    async (deviceName?: string) => {
      setBusyAuth(true);
      try {
        const g = await signInWithGoogleWeb('signin');
        const idToken = g.idToken;
        const googleName = g.displayName || undefined;
        const key = await getOrCreateDeviceKeyPair();
        const meta = defaultDeviceMeta();
        const res = await TrustDropApi.signInWithGoogle(
          DEFAULT_BACKEND_URL,
          {
            idToken,
            deviceName: deviceName?.trim() || meta.deviceName,
            deviceType: meta.deviceType,
            publicKey: key.publicKeySpkiB64,
            displayName: googleName,
          },
          DEFAULT_BACKUP_BACKEND_URL,
        );
        persistPrimaryAuth(res);
        showToast(
          res.isNewAccount
            ? `Created ${res.user.username} via Google`
            : `Signed in as ${res.user.username} — device added to your trusted devices`,
        );
      } finally {
        setBusyAuth(false);
      }
    },
    [persistPrimaryAuth, showToast],
  );

  const linkGoogleAccount = useCallback(
    async (mergeExisting = false) => {
      setBusyAuth(true);
      try {
        const g = await signInWithGoogleWeb('link');
        const idToken = g.idToken;
        const res = await withValidToken((s) =>
          TrustDropApi.linkGoogleAccount(s.serverUrl, s.token, { idToken, mergeExisting }, s.backupServerUrl),
        );
        if (res.authResult) {
          persistPrimaryAuth(res.authResult);
        }
        showToast(`Linked Google account ${res.googleEmail}`);
        refreshAll();
      } catch (err) {
        const msg = (err as Error).message || '';
        if (!mergeExisting && msg.toLowerCase().includes('already linked')) {
          if (window.confirm('This Google account already has a TrustDrop account. Switch to and merge with that account?')) {
            await linkGoogleAccount(true);
            return;
          }
        }
        showToast(msg || 'Failed to link Google account');
      } finally {
        setBusyAuth(false);
      }
    },
    [withValidToken, persistPrimaryAuth, showToast, refreshAll],
  );

  // Complete any Google redirect sign-in/link that resumed onto this page
  useEffect(() => {
    let alive = true;
    consumeGoogleRedirectResult()
      .then(async (redirected) => {
        if (!alive || !redirected) return;
        setBusyAuth(true);
        try {
          if (redirected.intent === 'link' && activeSessionRef.current) {
            const res = await withValidToken((s) =>
              TrustDropApi.linkGoogleAccount(
                s.serverUrl,
                s.token,
                { idToken: redirected.result.idToken, mergeExisting: false },
                s.backupServerUrl,
              ),
            );
            if (res.authResult) persistPrimaryAuth(res.authResult);
            showToast(`Linked Google account ${res.googleEmail}`);
            refreshAllRef.current();
          } else {
            const key = await getOrCreateDeviceKeyPair();
            const meta = defaultDeviceMeta();
            const res = await TrustDropApi.signInWithGoogle(
              DEFAULT_BACKEND_URL,
              {
                idToken: redirected.result.idToken,
                deviceName: meta.deviceName,
                deviceType: meta.deviceType,
                publicKey: key.publicKeySpkiB64,
                displayName: redirected.result.displayName || undefined,
              },
              DEFAULT_BACKUP_BACKEND_URL,
            );
            persistPrimaryAuth(res);
            showToast(
              res.isNewAccount
                ? `Created ${res.user.username} via Google`
                : `Signed in as ${res.user.username} — device added to your trusted devices`,
            );
          }
        } finally {
          if (alive) setBusyAuth(false);
        }
      })
      .catch((err) => {
        if (alive) showToast((err as Error).message || 'Google Sign-In failed');
      });
    return () => {
      alive = false;
    };
  }, [persistPrimaryAuth, withValidToken, showToast]);

  const recoverWithKey = useCallback(
    async (usernameOrHandle: string, recoveryKey: string, deviceName?: string) => {
      let cleanHandle = usernameOrHandle.trim();
      let cleanKey = recoveryKey.trim();
      if (cleanKey.startsWith('trustdrop://recover?')) {
        try {
          const parsed = new URL(cleanKey);
          const qrUser = parsed.searchParams.get('username')?.trim();
          const qrKey = parsed.searchParams.get('key')?.trim();
          if (qrUser && !cleanHandle) cleanHandle = qrUser;
          if (qrKey) cleanKey = qrKey;
        } catch {
          // ignore malformed URI; backend validator will report clearly
        }
      }
      if (cleanHandle.length < 3) {
        throw new Error('Enter your @username, invite code, or user ID (at least 3 characters)');
      }
      if (cleanKey.length < 16) {
        throw new Error('Enter a valid recovery key (TD-REC-...)');
      }
      setBusyAuth(true);
      try {
        const key = await getOrCreateDeviceKeyPair();
        const meta = defaultDeviceMeta();
        const res = await TrustDropApi.recoverWithKey(
          DEFAULT_BACKEND_URL,
          {
            usernameOrHandle: cleanHandle,
            recoveryKey: cleanKey,
            deviceName: deviceName?.trim() || meta.deviceName,
            deviceType: meta.deviceType,
            publicKey: key.publicKeySpkiB64,
          },
          DEFAULT_BACKUP_BACKEND_URL,
        );
        persistPrimaryAuth(res);
        showToast(`Account ${res.user.username} restored!`);
      } finally {
        setBusyAuth(false);
      }
    },
    [persistPrimaryAuth, showToast],
  );

  const cancelDeviceLink = useCallback(() => {
    if (linkPollTimerRef.current) {
      window.clearInterval(linkPollTimerRef.current);
      linkPollTimerRef.current = null;
    }
    setDeviceLinkInfo(null);
  }, []);

  const startDeviceLink = useCallback(
    async (deviceName?: string) => {
      cancelDeviceLink();
      setDeviceLinkError(null);
      const key = await getOrCreateDeviceKeyPair();
      const meta = defaultDeviceMeta();
      const info = await TrustDropApi.startDeviceLink(
        DEFAULT_BACKEND_URL,
        {
          deviceName: deviceName?.trim() || meta.deviceName,
          deviceType: meta.deviceType,
          publicKey: key.publicKeySpkiB64,
        },
        DEFAULT_BACKUP_BACKEND_URL,
      );
      setDeviceLinkInfo(info);
      linkPollTimerRef.current = window.setInterval(async () => {
        try {
          const poll = await TrustDropApi.pollDeviceLink(
            DEFAULT_BACKEND_URL,
            info.linkId,
            info.linkToken,
            DEFAULT_BACKUP_BACKEND_URL,
          );
          if (poll.status === 'APPROVED' && poll.authResult) {
            cancelDeviceLink();
            setDeviceLinkError(null);
            persistPrimaryAuth(poll.authResult);
            showToast(`Device approved & signed in as ${poll.authResult.user.username}`);
          } else if (poll.status === 'EXPIRED') {
            cancelDeviceLink();
            const msg = 'Device link code expired — generate a new one';
            setDeviceLinkError(msg);
            showToast(msg);
          }
        } catch (err) {
          if (err instanceof ApiError && (err.statusCode === 410 || err.statusCode === 404 || err.statusCode === 403)) {
            cancelDeviceLink();
            const msg = err.message || 'Device link code expired — generate a new one';
            setDeviceLinkError(msg);
            showToast(msg);
          }
        }
      }, 2500);
    },
    [cancelDeviceLink, persistPrimaryAuth, showToast],
  );

  const approveDeviceLink = useCallback(
    async (codeOrPayload: string) => {
      const dev = await withValidToken((s) =>
        TrustDropApi.approveDeviceLink(s.serverUrl, s.token, codeOrPayload, s.backupServerUrl),
      );
      showToast(`Approved ${dev.name}`);
      refreshAll();
    },
    [withValidToken, showToast, refreshAll],
  );

  const registerPasskey = useCallback(async () => {
    if (!window.PublicKeyCredential) {
      throw new Error('Passkeys are not supported in this environment');
    }
    const opts = await withValidToken((s) =>
      TrustDropApi.getPasskeyRegisterOptions(s.serverUrl, s.token, s.backupServerUrl),
    );
    const oj = opts.optionsJson;
    let cred: PublicKeyCredential | null;
    try {
      cred = (await navigator.credentials.create({
        publicKey: {
          ...oj,
          challenge: b64UrlToArrayBuffer(oj.challenge),
          user: { ...oj.user, id: b64UrlToArrayBuffer(oj.user.id) },
          excludeCredentials: oj.excludeCredentials?.map((c) => ({
            ...c,
            id: b64UrlToArrayBuffer(c.id),
          })),
        },
      })) as PublicKeyCredential | null;
    } catch (err) {
      throw formatWebAuthnError(err, 'Passkey creation failed');
    }
    if (!cred) throw new Error('Passkey creation cancelled');
    const resp = cred.response as AuthenticatorAttestationResponse;
    const registrationJson = {
      id: cred.id,
      rawId: arrayBufferToB64Url(cred.rawId),
      type: cred.type,
      response: {
        clientDataJSON: arrayBufferToB64Url(resp.clientDataJSON),
        attestationObject: arrayBufferToB64Url(resp.attestationObject),
      },
    };
    const res = await withValidToken((s) =>
      TrustDropApi.verifyPasskeyRegister(
        s.serverUrl,
        s.token,
        { challengeId: opts.challengeId, registrationJson, label: defaultDeviceMeta().deviceName },
        s.backupServerUrl,
      ),
    );
    setRecoveryStatus((prev) => ({
      ...prev,
      passkeyCount: res.passkeyCount ?? (prev.passkeyCount || 0) + 1,
    }));
    showToast('Passkey saved for 1-tap restore');
    refreshAll();
  }, [withValidToken, showToast, refreshAll]);

  const signInWithPasskey = useCallback(
    async (usernameOrHandle?: string, deviceName?: string) => {
      if (!window.PublicKeyCredential) {
        throw new Error('Passkeys are not supported in this browser');
      }
      setBusyAuth(true);
      try {
        const cleanHandle = usernameOrHandle?.trim() || undefined;
        const opts = await TrustDropApi.getPasskeyLoginOptions(
          DEFAULT_BACKEND_URL,
          cleanHandle,
          DEFAULT_BACKUP_BACKEND_URL,
        );
        const oj = opts.optionsJson;
        let cred: PublicKeyCredential | null;
        try {
          cred = (await navigator.credentials.get({
            publicKey: {
              ...oj,
              challenge: b64UrlToArrayBuffer(oj.challenge),
              allowCredentials: oj.allowCredentials?.map((c) => ({
                ...c,
                id: b64UrlToArrayBuffer(c.id),
              })),
            },
          })) as PublicKeyCredential | null;
        } catch (err) {
          throw formatWebAuthnError(err, 'Passkey verification failed');
        }
        if (!cred) throw new Error('Passkey cancelled');
        const resp = cred.response as AuthenticatorAssertionResponse;
        const assertionJson = {
          id: cred.id,
          rawId: arrayBufferToB64Url(cred.rawId),
          type: cred.type,
          response: {
            clientDataJSON: arrayBufferToB64Url(resp.clientDataJSON),
            authenticatorData: arrayBufferToB64Url(resp.authenticatorData),
            signature: arrayBufferToB64Url(resp.signature),
            ...(resp.userHandle ? { userHandle: arrayBufferToB64Url(resp.userHandle) } : {}),
          },
        };
        const key = await getOrCreateDeviceKeyPair();
        const meta = defaultDeviceMeta();
        const res = await TrustDropApi.verifyPasskeyLogin(
          DEFAULT_BACKEND_URL,
          {
            challengeId: opts.challengeId,
            assertionJson,
            deviceName: deviceName?.trim() || meta.deviceName,
            deviceType: meta.deviceType,
            publicKey: key.publicKeySpkiB64,
          },
          DEFAULT_BACKUP_BACKEND_URL,
        );
        persistPrimaryAuth(res);
        showToast(`Signed in via Passkey as ${res.user.username}`);
      } finally {
        setBusyAuth(false);
      }
    },
    [persistPrimaryAuth, showToast],
  );

  const rotateRecoveryKey = useCallback(async () => {
    const res = await withValidToken((s) =>
      TrustDropApi.rotateRecoveryKey(s.serverUrl, s.token, s.backupServerUrl),
    );
    setAuth((prev) => {
      if (!prev) return prev;
      const next = { ...prev, savedRecoveryKey: res.recoveryKey };
      localStorage.setItem(STORAGE_KEY, JSON.stringify(next));
      return next;
    });
    setRecoveryStatus((prev) => ({ ...prev, hasRecoveryKey: true }));
    showToast('New Recovery Key generated — save it securely');
    return res.recoveryKey;
  }, [withValidToken, showToast]);

  const rotateInviteCode = useCallback(async () => {
    const code = await withValidToken((s) =>
      TrustDropApi.rotateInviteCode(s.serverUrl, s.token, s.backupServerUrl),
    );
    setAuth((prev) => {
      if (!prev) return prev;
      const next = { ...prev, inviteCode: code };
      localStorage.setItem(STORAGE_KEY, JSON.stringify(next));
      return next;
    });
    showToast('Invite code rotated');
  }, [withValidToken, showToast]);

  const updateProfile = useCallback(
    async (patch: { username?: string; displayName?: string }) => {
      const u = await withValidToken((s) =>
        TrustDropApi.updateProfile(s.serverUrl, s.token, patch, s.backupServerUrl),
      );
      setAuth((prev) => {
        if (!prev) return prev;
        const next = { ...prev, username: u.username, displayName: u.displayName };
        localStorage.setItem(STORAGE_KEY, JSON.stringify(next));
        return next;
      });
      showToast('Profile updated');
    },
    [withValidToken, showToast],
  );

  const signOut = useCallback(async () => {
    if (auth) {
      await TrustDropApi.logout(auth.serverUrl, auth.token).catch(() => {});
    }
    localStorage.removeItem(STORAGE_KEY);
    setAuth(null);
    setDevices([]);
    setContacts([]);
    setGroups([]);
    setHistory([]);
    setNotifications([]);
    showToast('Signed out');
  }, [auth, showToast]);

  const requestDataDeletion = useCallback(
    async (params: {
      scope: 'HISTORY_ONLY' | 'FULL_ACCOUNT';
      confirmUsername?: string;
      reason?: string;
      feedback?: string;
    }) => {
      const res = await withValidToken((s) =>
        TrustDropApi.requestDataDeletion(s.serverUrl, s.token, params, s.backupServerUrl),
      );
      if (params.scope === 'HISTORY_ONLY') {
        refreshAll();
      }
      return res;
    },
    [withValidToken, refreshAll],
  );

  const finalizeAccountDeletionSignOut = useCallback(() => {
    localStorage.removeItem(STORAGE_KEY);
    setAuth(null);
    setDevices([]);
    setContacts([]);
    setGroups([]);
    setHistory([]);
    setNotifications([]);
  }, []);

  const ensureGuestQuickSession = useCallback(async () => {
    if (auth) return auth;
    if (guestAuth) return guestAuth;
    const key = await getOrCreateDeviceKeyPair();
    const meta = defaultDeviceMeta();
    const rand = Math.random().toString(36).slice(2, 7);
    const res = await TrustDropApi.register(
      DEFAULT_BACKEND_URL,
      {
        username: `@quick_${rand}`,
        displayName: `Guest (${meta.deviceName})`,
        deviceName: `${meta.deviceName} · Quick`,
        deviceType: meta.deviceType,
        publicKey: key.publicKeySpkiB64,
      },
      DEFAULT_BACKUP_BACKEND_URL,
    );
    return persistPrimaryAuth(res, true);
  }, [auth, guestAuth, persistPrimaryAuth]);

  const generateQuickDropSession = useCallback(
    async (opts?: { role?: 'receive' | 'send'; fileSummary?: Array<{ name: string; sizeBytes: number }> }) => {
      await ensureGuestQuickSession();
      const s = await withValidToken((sess) =>
        TrustDropApi.createQuickDropSession(sess.serverUrl, sess.token, opts, sess.backupServerUrl),
      );
      setQuickSession(s);
      return s;
    },
    [ensureGuestQuickSession, withValidToken],
  );

  const createQuickSendSession = useCallback(
    async (files: File[]) => {
      const fileSummary = files.map((f) => ({ name: f.name, sizeBytes: f.size }));
      const session = await generateQuickDropSession({ role: 'send', fileSummary });
      stagedQuickSendRef.current.set(session.quickToken, files);
      return session;
    },
    [generateQuickDropSession],
  );

  const requestQuickSendDownload = useCallback(
    async (peer: QuickDropPeer) => {
      await ensureGuestQuickSession();
      const deadline = Date.now() + 8000;
      while (wsRef.current?.readyState !== WebSocket.OPEN && Date.now() < deadline) {
        await new Promise((r) => setTimeout(r, 120));
      }
      const sent = sendSignaling('transfer:p2p-endpoint', peer.deviceId, peer.quickToken, {
        quickPull: true,
        quickToken: peer.quickToken,
      });
      if (!sent) {
        throw new Error('WebSocket connecting — please retry in a moment');
      }
      showToast(`Requested files from ${peer.displayName}`);
    },
    [ensureGuestQuickSession, sendSignaling, showToast],
  );

  const resolveQuickDropSession = useCallback(
    async (tokenOrUrl: string) => {
      await ensureGuestQuickSession();
      let clean = tokenOrUrl.trim();
      if (clean.includes('quick-drop/')) {
        clean = clean.split('quick-drop/')[1].split('?')[0];
      } else if (clean.includes('quick-send=') || clean.includes('quick=')) {
        try {
          const params = new URL(clean).searchParams;
          clean = params.get('quick-send') || params.get('quick') || clean;
        } catch {
          // ignore
        }
      }
      return withValidToken((sess) =>
        TrustDropApi.resolveQuickDropSession(sess.serverUrl, sess.token, clean, sess.backupServerUrl),
      );
    },
    [ensureGuestQuickSession, withValidToken],
  );

  const sendFilesToDevice = useCallback(
    async (
      target: { deviceId: string; deviceName: string; peerName: string; peerUsername: string; quickToken?: string },
      files: File[],
    ) => {
      const sess = await ensureGuestQuickSession();
      for (const file of files) {
        const transferId = `tx_${crypto.randomUUID().replace(/-/g, '').slice(0, 12)}`;
        const startedAt = Date.now();
        transferControlRef.current.set(transferId, {
          paused: false,
          cancelled: false,
          targetDeviceId: target.deviceId,
        });

        upsertActiveTransfer({
          transferId,
          fileName: file.name,
          fileSizeLabel: formatBytes(file.size),
          totalBytes: file.size,
          transferredBytes: 0,
          progress: 0,
          speedLabel: 'Hashing...',
          etaLabel: '—',
          direction: 'SENDING',
          peerName: target.peerName,
          peerUsername: target.peerUsername,
          deviceId: target.deviceId,
          deviceName: target.deviceName,
          path: 'WEBRTC_P2P',
          state: 'TRANSFERRING',
          sha256Preview: 'Computing...',
        });
        setTransferViewTrigger((n) => n + 1);

        const sha256Expected = await computeFileSha256(file);
        updateActiveProgress(transferId, { sha256Preview: sha256Expected.slice(0, 18) });

        const acceptPromise = new Promise<{
          ok: boolean;
          lanIps?: string[];
          lanPort?: number;
          lanToken?: string;
        }>((resolve) => {
          pendingAcceptRef.current.set(transferId, resolve);
          window.setTimeout(() => {
            if (pendingAcceptRef.current.has(transferId)) {
              pendingAcceptRef.current.delete(transferId);
              resolve({ ok: false });
            }
          }, 120_000);
        });

        const sentOffer = sendSignaling('transfer:offer', target.deviceId, transferId, {
          fileName: file.name,
          fileSizeBytes: file.size,
          sha256Expected,
          transferPath: 'WEBRTC_P2P',
          senderName: sess.displayName,
          senderUsername: sess.username,
          senderDeviceName: defaultDeviceMeta().deviceName,
          ...(target.quickToken ? { quickToken: target.quickToken } : {}),
        });

        if (sentOffer) {
          const kp = await generateEphemeralX25519();
          if (kp) {
            const saltB64 = randomSaltB64();
            e2eeSessionsRef.current.set(transferId, { localKp: kp, saltB64 });
            sendSignaling('transfer:key-exchange', target.deviceId, transferId, {
              ecdhPubB64: kp.publicKeyRawB64,
              saltB64,
            });
          }
        }

        if (!sentOffer) {
          updateActiveProgress(transferId, { state: 'FAILED' });
          removeActiveTransferDelayed(transferId);
          showToast('Signaling channel disconnected — please reconnect');
          continue;
        }

        const accepted = await acceptPromise;
        if (!accepted.ok) {
          updateActiveProgress(transferId, { state: 'CANCELLED' });
          removeActiveTransferDelayed(transferId);
          continue;
        }

        // WebRTC P2P DataChannel
        const iceServers = await withValidToken((s) =>
          TrustDropApi.getIceServers(s.serverUrl, s.token, s.backupServerUrl),
        ).catch(() => []);

        const rtc = new WebRtcSession(
          transferId,
          target.deviceId,
          iceServers,
          settingsRef.current.allowTurnFallback,
          sendSignaling,
        );
        rtcSessionsRef.current.set(transferId, rtc);
        const opened = await rtc.startOffer(15_000);

        let finalPath: TransferPath = rtc.selectedPath;
        let ok = false;
        let verified = false;
        let cancelled = false;

        if (opened) {
          const res = await sendFileOverWebRtc({
            session: rtc,
            transferId,
            file,
            sha256Expected,
            isPaused: () => Boolean(transferControlRef.current.get(transferId)?.paused),
            isCancelled: () => Boolean(transferControlRef.current.get(transferId)?.cancelled),
            callbacks: {
              onProgress: (tx, total, path) => {
                const elapsedSec = Math.max(0.25, (Date.now() - startedAt) / 1000);
                const speed = tx / elapsedSec;
                updateActiveProgress(transferId, {
                  transferredBytes: tx,
                  progress: total > 0 ? tx / total : 1,
                  speedLabel: formatSpeed(speed),
                  etaLabel: formatEta(total - tx, speed),
                  path,
                });
              },
              onStateChange: (state) => updateActiveProgress(transferId, { state }),
            },
          });
          ok = res.ok;
          verified = res.sha256Verified;
          cancelled = Boolean(res.cancelled);
          finalPath = res.path;
        }
        if (!ok && !cancelled && file.size <= 250 * 1024 * 1024) {
          // 3. WS Relay fallback when WebRTC P2P fails to open or drops mid-stream
          finalPath = 'TURN_RELAY';
          const relayRes = await sendFileOverWsRelay({
            transferId,
            targetDeviceId: target.deviceId,
            file,
            sendSignaling,
            registerAckHandler: (id, onAck) => {
              wsChunkAckHandlersRef.current.set(id, onAck);
              return () => {
                if (wsChunkAckHandlersRef.current.get(id) === onAck) {
                  wsChunkAckHandlersRef.current.delete(id);
                }
              };
            },
            getBufferedAmount: () => wsRef.current?.bufferedAmount ?? 0,
            encryptChunk: async (plain) => {
              const aesKey = e2eeSessionsRef.current.get(transferId)?.aesKey;
              return aesKey ? encryptChunkAesGcm(aesKey, plain) : null;
            },
            isPaused: () => Boolean(transferControlRef.current.get(transferId)?.paused),
            isCancelled: () => Boolean(transferControlRef.current.get(transferId)?.cancelled),
            callbacks: {
              onProgress: (tx, total, path) => {
                const elapsedSec = Math.max(0.25, (Date.now() - startedAt) / 1000);
                const speed = tx / elapsedSec;
                updateActiveProgress(transferId, {
                  transferredBytes: tx,
                  progress: total > 0 ? tx / total : 1,
                  speedLabel: formatSpeed(speed),
                  etaLabel: formatEta(total - tx, speed),
                  path,
                });
              },
              onStateChange: (state) => updateActiveProgress(transferId, { state }),
            },
          });
          ok = relayRes.ok;
          cancelled = Boolean(relayRes.cancelled);
          if (ok) {
            sendSignaling('transfer:complete', target.deviceId, transferId, {
              fileName: file.name,
              fileSizeBytes: file.size,
              sha256Hash: sha256Expected,
              transferPath: 'TURN_RELAY',
              sha256Verified: true,
            });
            verified = true;
          }
        }

        rtc.close();
        rtcSessionsRef.current.delete(transferId);

        updateActiveProgress(transferId, {
          state: ok ? 'COMPLETED' : cancelled ? 'CANCELLED' : 'FAILED',
          progress: ok ? 1 : undefined,
        });
        removeActiveTransferDelayed(transferId);

        if (ok) {
          await withValidToken((s) =>
            TrustDropApi.recordHistory(s.serverUrl, s.token, {
              transferId,
              senderDeviceId: s.deviceId,
              receiverDeviceId: target.deviceId,
              quickToken: target.quickToken,
              fileName: file.name,
              fileSizeBytes: file.size,
              sha256Hash: sha256Expected,
              transferPath: finalPath,
              status: 'COMPLETED',
              sha256Verified: verified,
            }),
          ).catch(() => {});
          showToast(`Sent ${file.name}${verified ? ' · SHA-256 verified' : ''}`);
          refreshAll();
        } else if (!cancelled) {
          showToast(`Failed to send ${file.name}`);
        }
      }
    },
    [
      ensureGuestQuickSession,
      upsertActiveTransfer,
      updateActiveProgress,
      removeActiveTransferDelayed,
      sendSignaling,
      withValidToken,
      showToast,
      refreshAll,
    ],
  );

  const sendFilesToDeviceRef = useRef(sendFilesToDevice);
  sendFilesToDeviceRef.current = sendFilesToDevice;

  const sendFilesToGroup = useCallback(
    async (group: TrustGroup, files: File[]) => {
      let sentCount = 0;
      for (const m of group.members) {
        if (m.userId === auth?.userId) continue;
        const contact = contacts.find((c) => c.userId === m.userId);
        if (!contact || contact.status === 'BLOCKED' || contact.permission === 'BLOCK') continue;
        const onlineDev = contact.devices.find((d) => d.isOnline && !d.isRevoked) || contact.devices.find((d) => !d.isRevoked);
        if (!onlineDev) continue;
        sentCount++;
        await sendFilesToDevice(
          {
            deviceId: onlineDev.deviceId,
            deviceName: onlineDev.name,
            peerName: contact.nickname || contact.displayName,
            peerUsername: contact.username,
          },
          files,
        );
      }
      if (sentCount === 0) {
        showToast('No eligible online group members found');
      }
    },
    [auth?.userId, contacts, sendFilesToDevice, showToast],
  );

  const acceptIncomingTransfer = useCallback(
    async (req: IncomingTransferRequest) => {
      setIncomingRequests((prev) => prev.filter((r) => r.requestId !== req.requestId));
      await startReceivingWebRtc(req);
    },
    [startReceivingWebRtc],
  );

  const rejectIncomingTransfer = useCallback(
    (req: IncomingTransferRequest) => {
      setIncomingRequests((prev) => prev.filter((r) => r.requestId !== req.requestId));
      sendSignaling('transfer:reject', req.fromDeviceId, req.requestId, {});
    },
    [sendSignaling],
  );

  const togglePauseTransfer = useCallback(
    (transferId: string) => {
      const ctrl = transferControlRef.current.get(transferId);
      if (!ctrl) return;
      ctrl.paused = !ctrl.paused;
      updateActiveProgress(transferId, { state: ctrl.paused ? 'PAUSED' : 'TRANSFERRING' });
      sendSignaling(ctrl.paused ? 'transfer:pause' : 'transfer:resume', ctrl.targetDeviceId, transferId, {});
    },
    [updateActiveProgress, sendSignaling],
  );

  const cancelTransfer = useCallback(
    (transferId: string) => {
      pendingOffersRef.current.delete(transferId);
      wsRelayRxRef.current.delete(transferId);
      wsChunkAckHandlersRef.current.delete(transferId);
      const rtc = rtcSessionsRef.current.get(transferId);
      if (rtc) {
        rtc.close();
        rtcSessionsRef.current.delete(transferId);
      }
      const ctrl = transferControlRef.current.get(transferId);
      if (ctrl) {
        ctrl.cancelled = true;
        sendSignaling('transfer:cancel', ctrl.targetDeviceId, transferId, {});
      }
      updateActiveProgress(transferId, { state: 'CANCELLED' });
      removeActiveTransferDelayed(transferId);
    },
    [sendSignaling, updateActiveProgress, removeActiveTransferDelayed],
  );

  const userProfile: UserProfile = useMemo(
    () =>
      auth
        ? {
            userId: auth.userId,
            username: auth.username,
            displayName: auth.displayName,
            inviteCode: auth.inviteCode,
            createdAt: auth.createdAt,
          }
        : {
            userId: guestAuth?.userId || '',
            username: guestAuth?.username || '@guest',
            displayName: guestAuth?.displayName || 'Quick Guest',
            inviteCode: '',
            createdAt: '',
          },
    [auth, guestAuth],
  );

  const value: ContextValue = {
    auth,
    guestAuth,
    isSignedIn: Boolean(auth),
    isGuestActive: !auth && Boolean(guestAuth),
    settings,
    resolvedTheme,
    wsConnected,
    fcmActiveOnServer,
    isInitialLoading,
    isRefreshing,
    busyAuth,
    toast,
    deletionCancelledInfo,
    dismissDeletionCancelledInfo: () => setDeletionCancelledInfo(null),
    userProfile,
    devices,
    contacts,
    groups,
    activeTransfers,
    history,
    notifications,
    incomingRequests,
    recoveryStatus,
    quickSession,
    deviceLinkInfo,
    deviceLinkError,
    transferViewTrigger,
    showToast,
    updateSettings,
    setServerUrls,
    suggestUsername,
    checkUsername,
    registerAccount,
    signInWithGoogle,
    linkGoogleAccount,
    recoverWithKey,
    startDeviceLink,
    cancelDeviceLink,
    approveDeviceLink,
    registerPasskey,
    signInWithPasskey,
    rotateRecoveryKey,
    rotateInviteCode,
    updateProfile,
    signOut,
    requestDataDeletion,
    finalizeAccountDeletionSignOut,
    refreshAll,
    renameDevice: async (id, name) => {
      await withValidToken((s) => TrustDropApi.renameDevice(s.serverUrl, s.token, id, name, s.backupServerUrl));
      showToast('Device renamed');
      refreshAll();
    },
    revokeDevice: async (id) => {
      await withValidToken((s) => TrustDropApi.revokeDevice(s.serverUrl, s.token, id, s.backupServerUrl));
      showToast('Device revoked');
      refreshAll();
    },
    deleteDevice: async (id) => {
      await withValidToken((s) => TrustDropApi.deleteDevice(s.serverUrl, s.token, id, s.backupServerUrl));
      showToast('Device deleted');
      refreshAll();
    },
    claimTvPair: async (pairToken, tvName) => {
      await withValidToken((s) => TrustDropApi.claimTvPair(s.serverUrl, s.token, pairToken, tvName, s.backupServerUrl));
      showToast('TV paired to your trusted devices');
      refreshAll();
    },
    sendContactRequest: async (query) => {
      await withValidToken((s) => TrustDropApi.sendContactRequest(s.serverUrl, s.token, query, s.backupServerUrl));
      showToast('Trust request sent');
      refreshAll();
    },
    acceptContact: async (id) => {
      await withValidToken((s) => TrustDropApi.acceptContact(s.serverUrl, s.token, id, s.backupServerUrl));
      showToast('Contact accepted');
      refreshAll();
    },
    rejectContact: async (id) => {
      await withValidToken((s) => TrustDropApi.rejectContact(s.serverUrl, s.token, id, s.backupServerUrl));
      showToast('Request declined');
      refreshAll();
    },
    patchContact: async (id, patch) => {
      await withValidToken((s) => TrustDropApi.patchContact(s.serverUrl, s.token, id, patch, s.backupServerUrl));
      showToast('Contact updated');
      refreshAll();
    },
    deleteContact: async (id) => {
      await withValidToken((s) => TrustDropApi.deleteContact(s.serverUrl, s.token, id, s.backupServerUrl));
      showToast('Contact removed');
      refreshAll();
    },
    createGroup: async (name, description, memberUserIds) => {
      await withValidToken((s) =>
        TrustDropApi.createGroup(s.serverUrl, s.token, { name, description, memberUserIds }, s.backupServerUrl),
      );
      showToast(`Group "${name}" created`);
      refreshAll();
    },
    renameGroup: async (groupId, name) => {
      await withValidToken((s) => TrustDropApi.renameGroup(s.serverUrl, s.token, groupId, name, s.backupServerUrl));
      showToast('Group renamed');
      refreshAll();
    },
    addGroupMember: async (groupId, userId) => {
      await withValidToken((s) => TrustDropApi.addGroupMember(s.serverUrl, s.token, groupId, userId, s.backupServerUrl));
      showToast('Member added');
      refreshAll();
    },
    removeGroupMember: async (groupId, userId) => {
      await withValidToken((s) => TrustDropApi.removeGroupMember(s.serverUrl, s.token, groupId, userId, s.backupServerUrl));
      showToast('Member removed');
      refreshAll();
    },
    markAllNotificationsRead: async () => {
      await withValidToken((s) => TrustDropApi.markAllNotificationsRead(s.serverUrl, s.token, s.backupServerUrl));
      refreshAll();
    },
    ensureGuestQuickSession,
    generateQuickDropSession,
    createQuickSendSession,
    requestQuickSendDownload,
    resolveQuickDropSession,
    sendFilesToDevice,
    sendFilesToGroup,
    acceptIncomingTransfer,
    rejectIncomingTransfer,
    togglePauseTransfer,
    cancelTransfer,
  };

  return <TrustDropContext.Provider value={value}>{children}</TrustDropContext.Provider>;
};

export function useTrustDrop(): ContextValue {
  const ctx = useContext(TrustDropContext);
  if (!ctx) throw new Error('useTrustDrop must be used inside TrustDropProvider');
  return ctx;
}
