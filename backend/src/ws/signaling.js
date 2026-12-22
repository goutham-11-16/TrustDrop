import { WebSocketServer } from 'ws';
import { z } from 'zod';
import { isRealSha256Hash, newId, verifyAccessToken } from '../security/crypto.js';

const RELAY_TYPES = [
  'transfer:offer',
  'transfer:accept',
  'transfer:reject',
  'transfer:key-exchange',
  'transfer:p2p-endpoint',
  'transfer:chunk',
  'transfer:chunk-ack',
  'transfer:pause',
  'transfer:resume',
  'transfer:cancel',
  'transfer:complete',
  'rtc:sdp-offer',
  'rtc:sdp-answer',
  'rtc:ice-candidate',
];

const RELAY_TYPE_SET = new Set(RELAY_TYPES);

const MAX_TRANSFER_BYTES = 50 * 1024 * 1024 * 1024; // 50 GiB max single transfer metadata cap

const completePayloadSchema = z
  .object({
    fileName: z.string().min(1).max(260),
    fileSizeBytes: z.number().int().min(0).max(MAX_TRANSFER_BYTES),
    sha256Hash: z.string().min(1).max(128).optional(),
    transferPath: z.enum(['LAN_DIRECT', 'WEBRTC_P2P', 'TURN_RELAY']).optional(),
    sha256Verified: z.boolean().optional(),
  })
  .passthrough()
  .refine(
    (p) => !p.sha256Verified || isRealSha256Hash(p.sha256Hash),
    { message: 'sha256Hash is required when sha256Verified is true' },
  );

const offerPayloadSchema = z
  .object({
    fileName: z.string().min(1).max(260),
    fileSizeBytes: z.number().int().min(0).max(MAX_TRANSFER_BYTES),
    sha256Expected: z.string().min(1).max(128).optional(),
    transferPath: z.enum(['LAN_DIRECT', 'WEBRTC_P2P', 'TURN_RELAY']).optional(),
    quickToken: z.string().min(6).max(80).optional(),
  })
  .passthrough();

const chunkPayloadSchema = z
  .object({
    index: z.number().int().min(0),
    totalChunks: z.number().int().min(1),
    dataB64: z.string().max(115_000).optional(),
    cipherB64: z.string().max(125_000).optional(),
    ivB64: z.string().max(64).optional(),
    authTagB64: z.string().max(64).optional(),
    e2eeAlg: z.string().max(40).optional(),
  })
  .passthrough()
  .refine(
    (p) => typeof p.dataB64 === 'string' || typeof p.cipherB64 === 'string',
    { message: 'Either dataB64 or cipherB64 must be provided' },
  );

const wsFrameSchema = z.discriminatedUnion('type', [
  z.object({ type: z.literal('ping') }),
  ...RELAY_TYPES.map((typeName) =>
    z.object({
      type: z.literal(typeName),
      targetDeviceId: z.string().min(4).max(80),
      transferId: z.string().min(1).max(80).nullable().optional(),
      payload: z.record(z.string(), z.unknown()).optional(),
    }),
  ),
]);

const MAX_SOCKETS_PER_DEVICE = 3;
const MAX_SOCKETS_PER_USER = 15;
const WS_MAX_PAYLOAD_BYTES = 128 * 1024;
const WS_MSG_WINDOW_MS = 5000;
const WS_MSG_MAX_PER_WINDOW = 250;
const WS_CHUNK_MAX_PER_WINDOW = 2000;

export function createSignalingHub({ config, db, pubSubFactory = null, fcm = null }) {
  const serverId = newId('srv');
  const wss = new WebSocketServer({ noServer: true, maxPayload: WS_MAX_PAYLOAD_BYTES });
  const deviceSockets = new Map(); // deviceId -> Set<WebSocket>
  const userOnlineDevices = new Map(); // userId -> Set<deviceId>
  const remoteOnlineDevices = new Map(); // deviceId -> { userId, serverId }
  const relayPolicyCache = new Map(); // `${senderDev}:${targetDev}` -> { allowed, autoAcceptHint, expiresAt }
  const activeQuickTransfers = new Map(); // transferId -> { senderDeviceId, receiverDeviceId, expiresAt }
  let relayFramesForwarded = 0;
  let relayBytesForwarded = 0;
  let bus = null;
  let presenceRefreshTimer = null;

  function invalidatePolicyCacheForDevice(deviceId) {
    if (!deviceId) return;
    for (const key of relayPolicyCache.keys()) {
      if (key.includes(deviceId)) relayPolicyCache.delete(key);
    }
  }

  wss.on('error', (err) => {
    console.error('[trustdrop-ws] WebSocketServer error:', err.message);
  });

  function sendJson(ws, payload) {
    if (ws && ws.readyState === 1) {
      try {
        ws.send(JSON.stringify(payload));
      } catch {
        // socket closed concurrently
      }
    }
  }

  function deliverLocal(deviceId, payload) {
    const sockets = deviceSockets.get(deviceId);
    if (!sockets) return false;
    let delivered = false;
    for (const ws of sockets) {
      if (ws.readyState === 1) {
        sendJson(ws, payload);
        delivered = true;
      }
    }
    return delivered;
  }

  function deliverLocalUser(userId, payload, excludeDeviceId = null) {
    const devs = userOnlineDevices.get(userId);
    if (!devs) return;
    for (const devId of devs) {
      if (excludeDeviceId && devId === excludeDeviceId) continue;
      deliverLocal(devId, payload);
    }
  }

  function disconnectLocalDevice(deviceId, reason = 'Session closed') {
    const sockets = deviceSockets.get(deviceId);
    if (!sockets) return;
    for (const ws of sockets) {
      try {
        sendJson(ws, { type: 'session:revoked', reason });
        ws.close(4001, reason);
      } catch {
        // ignore close failures
      }
    }
  }

  function migrateLocalDevice(deviceId, info = {}) {
    const sockets = deviceSockets.get(deviceId);
    if (!sockets) return;
    const reason = 'Account synced with Google';
    for (const ws of sockets) {
      try {
        sendJson(ws, {
          type: 'session:migrated',
          targetUserId: info.targetUserId || null,
          username: info.username || null,
          googleEmail: info.googleEmail || null,
          reason,
        });
        ws.close(4002, reason);
      } catch {
        // ignore close failures
      }
    }
  }

  async function publishCluster(msg) {
    if (!bus) return;
    try {
      await bus.publish({ origin: serverId, ...msg });
    } catch {
      // ignore transient publish errors
    }
  }

  async function handleClusterEvent(msg) {
    if (!msg || msg.origin === serverId) return;
    if (msg.kind === 'presence') {
      if (msg.online) {
        remoteOnlineDevices.set(msg.deviceId, { userId: msg.userId, serverId: msg.origin });
      } else {
        const cur = remoteOnlineDevices.get(msg.deviceId);
        if (!cur || cur.serverId === msg.origin) {
          remoteOnlineDevices.delete(msg.deviceId);
        }
      }
    } else if (msg.kind === 'relay') {
      deliverLocal(msg.targetDeviceId, msg.envelope);
    } else if (msg.kind === 'relay_ref') {
      if (!deviceSockets.has(msg.targetDeviceId)) return;
      try {
        const row = await db.get('SELECT payload_json FROM ws_relay_queue WHERE msg_id = $1', [msg.msgId]);
        if (row?.payload_json) {
          await db.run('DELETE FROM ws_relay_queue WHERE msg_id = $1', [msg.msgId]).catch(() => {});
          deliverLocal(msg.targetDeviceId, JSON.parse(row.payload_json));
        }
      } catch {
        // ignore malformed or already consumed queue entry
      }
    } else if (msg.kind === 'broadcast_user') {
      deliverLocalUser(msg.userId, msg.payload, msg.excludeDeviceId || null);
    } else if (msg.kind === 'disconnect_device') {
      disconnectLocalDevice(msg.deviceId, msg.reason || 'Session closed');
    } else if (msg.kind === 'migrate_device') {
      migrateLocalDevice(msg.deviceId, msg.info || {});
    }
  }

  async function initCluster() {
    const createSub = pubSubFactory || (typeof db.createPubSub === 'function' ? db.createPubSub.bind(db) : null);
    if (!createSub) return;
    try {
      const existing = await db.all(
        'SELECT device_id, user_id, server_id FROM ws_online_devices WHERE server_id != $1',
        [serverId],
      );
      for (const row of existing) {
        remoteOnlineDevices.set(row.device_id, { userId: row.user_id, serverId: row.server_id });
      }
      bus = await createSub('trustdrop_ws_bus', (ev) => {
        handleClusterEvent(ev).catch(() => {});
      });
      presenceRefreshTimer = setInterval(() => {
        if (deviceSockets.size === 0) return;
        const now = new Date().toISOString();
        db.run('UPDATE ws_online_devices SET updated_at = $1 WHERE server_id = $2', [now, serverId]).catch(() => {});
      }, 60_000);
      presenceRefreshTimer.unref?.();
    } catch (err) {
      console.error('[trustdrop-ws] cluster sync init warning:', err.message);
    }
  }

  function isDeviceOnline(deviceId) {
    const set = deviceSockets.get(deviceId);
    if (Boolean(set && set.size > 0)) return true;
    return remoteOnlineDevices.has(deviceId);
  }

  function onlineDeviceCount() {
    const seen = new Set(remoteOnlineDevices.keys());
    for (const [devId, set] of deviceSockets.entries()) {
      if (set.size > 0) seen.add(devId);
    }
    return seen.size;
  }

  function broadcastUserEvent(userId, payload, excludeDeviceId = null) {
    deliverLocalUser(userId, payload, excludeDeviceId);
    if (bus) {
      publishCluster({ kind: 'broadcast_user', userId, payload, excludeDeviceId }).catch(() => {});
    }
  }

  async function sendToDevice(deviceId, payload) {
    if (deliverLocal(deviceId, payload)) return true;
    if (!bus) return false;

    let remoteOnline = remoteOnlineDevices.has(deviceId);
    if (!remoteOnline) {
      const row = await db.get('SELECT user_id, server_id FROM ws_online_devices WHERE device_id = $1', [deviceId]).catch(() => null);
      if (row && row.server_id !== serverId) {
        remoteOnlineDevices.set(deviceId, { userId: row.user_id, serverId: row.server_id });
        remoteOnline = true;
      }
    }
    if (!remoteOnline) return false;

    const encoded = JSON.stringify(payload);
    if (Buffer.byteLength(encoded, 'utf8') < 7000) {
      await publishCluster({ kind: 'relay', targetDeviceId: deviceId, envelope: payload });
    } else {
      const msgId = newId('qmsg');
      const expiresAt = new Date(Date.now() + 2 * 60_000).toISOString();
      await db.run(
        `INSERT INTO ws_relay_queue (msg_id, target_device_id, payload_json, expires_at)
         VALUES ($1, $2, $3, $4)`,
        [msgId, deviceId, encoded, expiresAt],
      );
      await publishCluster({ kind: 'relay_ref', targetDeviceId: deviceId, msgId });
    }
    return true;
  }

  async function notifyPresenceChange(userId, deviceId, isOnline) {
    const payload = {
      type: 'presence:update',
      userId,
      deviceId,
      isOnline,
      timestamp: new Date().toISOString(),
    };
    broadcastUserEvent(userId, payload, deviceId);

    const contacts = await db.all(
      `SELECT c.owner_user_id
       FROM contacts c
       JOIN contacts rev
         ON rev.owner_user_id = $1 AND rev.contact_user_id = c.owner_user_id
       WHERE c.contact_user_id = $2
         AND c.status = 'ACCEPTED' AND c.transfer_permission != 'BLOCK'
         AND rev.status = 'ACCEPTED' AND rev.transfer_permission != 'BLOCK'`,
      [userId, userId],
    );
    for (const row of contacts) {
      broadcastUserEvent(row.owner_user_id, payload);
    }

    const sharedUsers = await db.all(
      'SELECT user_id FROM shared_device_access WHERE device_id = $1 AND user_id != $2',
      [deviceId, userId],
    );
    for (const row of sharedUsers) {
      broadcastUserEvent(row.user_id, payload);
    }
  }

  function disconnectDevice(deviceId, reason = 'Session closed') {
    invalidatePolicyCacheForDevice(deviceId);
    disconnectLocalDevice(deviceId, reason);
    if (bus) {
      publishCluster({ kind: 'disconnect_device', deviceId, reason }).catch(() => {});
    }
  }

  function migrateDeviceSession(deviceId, info = {}) {
    invalidatePolicyCacheForDevice(deviceId);
    migrateLocalDevice(deviceId, info);
    if (bus) {
      publishCluster({ kind: 'migrate_device', deviceId, info }).catch(() => {});
    }
  }

  async function checkTrustPolicy(senderUserId, receiverUserId, targetDeviceId = null, senderDeviceId = null) {
    if (senderUserId === receiverUserId) {
      return { allowed: true, autoAcceptHint: true };
    }
    if (targetDeviceId) {
      const sharedTarget = await db.get(
        'SELECT role FROM shared_device_access WHERE device_id = $1 AND user_id = $2',
        [targetDeviceId, senderUserId],
      );
      if (sharedTarget) {
        return { allowed: true, autoAcceptHint: false };
      }
    }
    if (senderDeviceId) {
      const sharedSender = await db.get(
        'SELECT role FROM shared_device_access WHERE device_id = $1 AND user_id = $2',
        [senderDeviceId, receiverUserId],
      );
      if (sharedSender) {
        return { allowed: true, autoAcceptHint: false };
      }
    }
    const contactRows = await db.all(
      `SELECT owner_user_id, status, transfer_permission
       FROM contacts
       WHERE (owner_user_id = $1 AND contact_user_id = $2)
          OR (owner_user_id = $3 AND contact_user_id = $4)`,
      [receiverUserId, senderUserId, senderUserId, receiverUserId],
    );
    const receiverView = contactRows.find((r) => r.owner_user_id === receiverUserId);
    const senderView = contactRows.find((r) => r.owner_user_id === senderUserId);
    if (!receiverView || receiverView.status !== 'ACCEPTED' || receiverView.transfer_permission === 'BLOCK') {
      return { allowed: false, autoAcceptHint: false };
    }
    if (!senderView || senderView.status !== 'ACCEPTED') {
      return { allowed: false, autoAcceptHint: false };
    }
    return {
      allowed: true,
      autoAcceptHint: receiverView.transfer_permission === 'ALWAYS_ACCEPT',
    };
  }

  const FAST_CACHE_RELAY_TYPES = new Set([
    'transfer:key-exchange',
    'transfer:chunk',
    'transfer:chunk-ack',
    'transfer:pause',
    'transfer:resume',
    'transfer:p2p-endpoint',
    'rtc:sdp-offer',
    'rtc:sdp-answer',
    'rtc:ice-candidate',
  ]);

  async function handleRelayMessage(sender, ws, msg) {
    const targetDeviceId = typeof msg.targetDeviceId === 'string' ? msg.targetDeviceId.trim() : '';
    if (!targetDeviceId) {
      return sendJson(ws, { type: 'error', code: 'MISSING_TARGET', message: 'targetDeviceId is required' });
    }

    const cacheKey = `${sender.deviceId}->${targetDeviceId}`;
    let policy = null;
    const nowMs = Date.now();
    if (FAST_CACHE_RELAY_TYPES.has(msg.type)) {
      const cached = relayPolicyCache.get(cacheKey);
      if (cached && cached.expiresAt > nowMs) {
        policy = cached;
      }
    }

    if (!policy) {
      const devRows = await db.all(
        `SELECT device_id, user_id, revoked_at FROM devices WHERE device_id IN ($1, $2)`,
        [sender.deviceId, targetDeviceId],
      );
      const senderDev = devRows.find((d) => d.device_id === sender.deviceId);
      if (!senderDev || senderDev.revoked_at !== null) {
        invalidatePolicyCacheForDevice(sender.deviceId);
        disconnectDevice(sender.deviceId, 'Device revoked');
        return;
      }
      const targetDev = devRows.find((d) => d.device_id === targetDeviceId);
      if (!targetDev || targetDev.revoked_at !== null) {
        relayPolicyCache.delete(cacheKey);
        return sendJson(ws, {
          type: 'error',
          transferId: msg.transferId || null,
          code: 'TARGET_UNAVAILABLE',
          message: 'Target device does not exist or has been revoked',
        });
      }

      let usedQuickTransfer = false;
      let checked = await checkTrustPolicy(sender.userId, targetDev.user_id, targetDeviceId, sender.deviceId);
      if (!checked.allowed && msg.transferId) {
        const quickTx = activeQuickTransfers.get(msg.transferId);
        if (quickTx) {
          if (quickTx.expiresAt <= nowMs) {
            activeQuickTransfers.delete(msg.transferId);
          } else {
            const pairMatches =
              (quickTx.senderDeviceId === sender.deviceId && quickTx.receiverDeviceId === targetDeviceId) ||
              (quickTx.receiverDeviceId === sender.deviceId && quickTx.senderDeviceId === targetDeviceId);
            if (pairMatches) {
              usedQuickTransfer = true;
              checked = { allowed: true, autoAcceptHint: true };
            }
          }
        }
      }
      if (
        !checked.allowed &&
        (msg.type === 'transfer:offer' || msg.type === 'transfer:p2p-endpoint') &&
        typeof msg.payload?.quickToken === 'string' &&
        (msg.transferId || msg.payload?.quickPull === true)
      ) {
        const quickToken = msg.payload.quickToken.trim();
        const quickRow = await db.get(
          `SELECT quick_token, role, receiver_user_id, receiver_device_id, expires_at
           FROM quick_drop_sessions
           WHERE quick_token = $1 AND (receiver_device_id = $2 OR (role = 'send' AND receiver_device_id = $3))`,
          [quickToken, targetDeviceId, sender.deviceId],
        );
        if (quickRow && new Date(quickRow.expires_at).getTime() > nowMs) {
          const blockCheck = await db.get(
            `SELECT status, transfer_permission FROM contacts
             WHERE owner_user_id = $1 AND contact_user_id = $2`,
            [quickRow.receiver_user_id, sender.userId],
          );
          if (!blockCheck || (blockCheck.status !== 'BLOCKED' && blockCheck.transfer_permission !== 'BLOCK')) {
            if (msg.transferId) {
              activeQuickTransfers.set(msg.transferId, {
                senderDeviceId: sender.deviceId,
                receiverDeviceId: targetDeviceId,
                expiresAt: nowMs + 30 * 60_000,
              });
            }
            usedQuickTransfer = true;
            checked = { allowed: true, autoAcceptHint: true };
          }
        }
      }
      if (!checked.allowed) {
        relayPolicyCache.delete(cacheKey);
        return sendJson(ws, {
          type: 'error',
          transferId: msg.transferId || null,
          code: 'TRUST_DENIED',
          message: 'Signalling blocked: peer is not an accepted trusted contact',
        });
      }
      policy = {
        allowed: true,
        autoAcceptHint: checked.autoAcceptHint,
        targetUserId: targetDev.user_id,
        expiresAt: nowMs + 120_000,
      };
      if (!usedQuickTransfer) {
        relayPolicyCache.set(cacheKey, policy);
      }
    }

    const envelope = {
      type: msg.type,
      transferId: msg.transferId || null,
      fromUserId: sender.userId,
      fromUsername: sender.username,
      fromDisplayName: sender.displayName,
      fromDeviceId: sender.deviceId,
      fromDeviceName: sender.deviceName,
      targetDeviceId,
      payload: msg.payload || {},
      ...(msg.type === 'transfer:offer' ? { autoAcceptHint: policy.autoAcceptHint } : {}),
      timestamp: new Date().toISOString(),
    };

    if (msg.type === 'transfer:offer') {
      const check = offerPayloadSchema.safeParse(msg.payload);
      if (!check.success) {
        return sendJson(ws, {
          type: 'error',
          transferId: msg.transferId || null,
          code: 'INVALID_PAYLOAD',
          message: 'Invalid transfer:offer payload',
        });
      }
    } else if (msg.type === 'transfer:chunk') {
      const check = chunkPayloadSchema.safeParse(msg.payload);
      if (!check.success) {
        return sendJson(ws, {
          type: 'error',
          transferId: msg.transferId || null,
          code: 'INVALID_PAYLOAD',
          message: 'Invalid transfer:chunk payload',
        });
      }
    } else if (msg.type === 'transfer:complete') {
      const check = completePayloadSchema.safeParse(msg.payload);
      if (!check.success) {
        return sendJson(ws, {
          type: 'error',
          transferId: msg.transferId || null,
          code: 'INVALID_PAYLOAD',
          message: 'Invalid transfer:complete payload',
        });
      }
    }

    const delivered = await sendToDevice(targetDeviceId, envelope);
    if (delivered) {
      relayFramesForwarded += 1;
      const payloadData = msg.payload?.cipherB64 || msg.payload?.dataB64;
      if (typeof payloadData === 'string') {
        relayBytesForwarded += Math.floor((payloadData.length * 3) / 4);
      }
    }
    if (!delivered) {
      if (msg.type === 'transfer:offer' && msg.transferId) {
        const targetRow = await db.get(
          'SELECT user_id, fcm_token, revoked_at FROM devices WHERE device_id = $1',
          [targetDeviceId],
        );
        if (targetRow && targetRow.revoked_at === null) {
          const expiresAt = new Date(Date.now() + 60_000).toISOString();
          await db.run(
            `INSERT INTO pending_transfer_offers
               (transfer_id, sender_user_id, sender_device_id, target_user_id, target_device_id, offer_json, expires_at, created_at)
             VALUES ($1, $2, $3, $4, $5, $6, $7, $8)
             ON CONFLICT (transfer_id) DO UPDATE SET offer_json = EXCLUDED.offer_json, expires_at = EXCLUDED.expires_at`,
            [
              msg.transferId,
              sender.userId,
              sender.deviceId,
              targetRow.user_id,
              targetDeviceId,
              JSON.stringify(envelope),
              expiresAt,
              envelope.timestamp,
            ],
          );
          if (fcm?.isConfigured && targetRow.fcm_token) {
            const pushResult = await fcm.sendHighPriorityData({
              token: targetRow.fcm_token,
              data: {
                type: 'transfer:offer',
                transferId: msg.transferId,
                fromUserId: sender.userId,
                fromUsername: sender.username,
                fromDisplayName: sender.displayName,
                fromDeviceId: sender.deviceId,
                fromDeviceName: sender.deviceName,
                targetDeviceId,
                fileName: String(msg.payload.fileName || ''),
                fileSizeBytes: String(msg.payload.fileSizeBytes ?? 0),
                sha256Expected: String(msg.payload.sha256Expected || ''),
                transferPath: String(msg.payload.transferPath || 'LAN_DIRECT'),
                autoAcceptHint: String(Boolean(policy.autoAcceptHint)),
                quickToken: String(msg.payload.quickToken || ''),
                timestamp: envelope.timestamp,
              },
            });
            if (pushResult?.sent) {
              sendJson(ws, {
                type: 'transfer:push-waking',
                targetDeviceId,
                transferId: msg.transferId,
              });
              return;
            }
            console.warn(
              `[trustdrop-fcm device=${targetDeviceId}] push failed (status=${pushResult?.status ?? 'n/a'} reason=${pushResult?.reason ?? ''}): ${pushResult?.error ?? ''}`,
            );
            if (pushResult?.status === 404 || String(pushResult?.error || '').includes('UNREGISTERED')) {
              await db
                .run('UPDATE devices SET fcm_token = NULL, fcm_updated_at = NULL WHERE device_id = $1', [targetDeviceId])
                .catch(() => {});
            }
          }
        }
      }
      sendJson(ws, {
        type: 'peer:offline',
        targetDeviceId,
        transferId: msg.transferId || null,
      });
      return;
    }

    if (msg.type === 'transfer:complete') {
      const transferId = msg.transferId || newId('tx');
      await db.run(
        `INSERT INTO transfer_history (
           transfer_id, sender_user_id, receiver_user_id,
           sender_device_id, receiver_device_id,
           file_name, file_size_bytes, sha256_hash,
           transfer_path, status, sha256_verified, created_at
         ) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12)
         ON CONFLICT (transfer_id) DO NOTHING`,
        [
          transferId,
          sender.userId,
          policy.targetUserId,
          sender.deviceId,
          targetDeviceId,
          String(msg.payload.fileName).slice(0, 260),
          Number(msg.payload.fileSizeBytes),
          String(msg.payload.sha256Hash || 'sha256:pending').slice(0, 128),
          ['LAN_DIRECT', 'WEBRTC_P2P', 'TURN_RELAY'].includes(msg.payload.transferPath)
            ? msg.payload.transferPath
            : 'WEBRTC_P2P',
          'COMPLETED',
          msg.payload.sha256Verified ? 1 : 0,
          envelope.timestamp,
        ],
      );
    }
  }

  wss.on('connection', async (ws, sender) => {
    ws.on('error', (err) => {
      console.error(`[trustdrop-ws device=${sender.deviceId}] socket error:`, err.message);
    });

    const { userId, deviceId } = sender;
    if (!deviceSockets.has(deviceId)) deviceSockets.set(deviceId, new Set());
    const wasOnline = deviceSockets.get(deviceId).size > 0;
    deviceSockets.get(deviceId).add(ws);

    if (!userOnlineDevices.has(userId)) userOnlineDevices.set(userId, new Set());
    userOnlineDevices.get(userId).add(deviceId);

    const now = new Date().toISOString();
    await db.run('UPDATE devices SET last_seen = $1 WHERE device_id = $2', [now, deviceId]).catch(() => {});
    if (bus && !wasOnline) {
      await db.run(
        `INSERT INTO ws_online_devices (device_id, user_id, server_id, updated_at)
         VALUES ($1, $2, $3, $4)
         ON CONFLICT (device_id) DO UPDATE SET user_id = EXCLUDED.user_id, server_id = EXCLUDED.server_id, updated_at = EXCLUDED.updated_at`,
        [deviceId, userId, serverId, now],
      ).catch(() => {});
      remoteOnlineDevices.delete(deviceId);
      publishCluster({ kind: 'presence', deviceId, userId, online: true }).catch(() => {});
    }

    sendJson(ws, {
      type: 'session:ready',
      userId,
      deviceId,
      serverTime: now,
    });

    // Deliver any queued incoming transfer:offers woken by high-priority FCM push while socket was offline
    try {
      const pendingOffers = await db.all(
        `SELECT transfer_id, offer_json FROM pending_transfer_offers
         WHERE target_device_id = $1 AND expires_at >= $2 ORDER BY created_at ASC`,
        [deviceId, now],
      );
      for (const row of pendingOffers) {
        try {
          const parsedOffer = JSON.parse(row.offer_json);
          if (parsedOffer?.payload?.quickToken && parsedOffer?.fromDeviceId && parsedOffer?.targetDeviceId) {
            activeQuickTransfers.set(row.transfer_id, {
              senderDeviceId: parsedOffer.fromDeviceId,
              receiverDeviceId: parsedOffer.targetDeviceId,
              expiresAt: Date.now() + 30 * 60_000,
            });
          }
          sendJson(ws, parsedOffer);
        } catch {
          // ignore malformed queued offer
        }
      }
      if (pendingOffers.length > 0) {
        await db.run('DELETE FROM pending_transfer_offers WHERE target_device_id = $1', [deviceId]);
      }
    } catch {
      // ignore queued offer flush errors
    }

    if (!wasOnline) {
      notifyPresenceChange(userId, deviceId, true).catch(() => {});
    }

    ws.isAlive = true;
    ws.on('pong', () => {
      ws.isAlive = true;
    });

    let msgWindowStart = Date.now();
    let msgWindowCount = 0;
    let chunkWindowCount = 0;
    let relayQueue = Promise.resolve();

    ws.on('message', (raw) => {
      const nowMs = Date.now();
      if (nowMs - msgWindowStart > WS_MSG_WINDOW_MS) {
        msgWindowStart = nowMs;
        msgWindowCount = 0;
        chunkWindowCount = 0;
      }

      let parsedJson;
      try {
        parsedJson = JSON.parse(raw.toString('utf8'));
      } catch {
        msgWindowCount += 1;
        if (msgWindowCount > WS_MSG_MAX_PER_WINDOW) {
          sendJson(ws, { type: 'error', code: 'RATE_LIMITED', message: 'WebSocket message rate limit exceeded' });
          return;
        }
        sendJson(ws, { type: 'error', code: 'BAD_JSON', message: 'Invalid JSON frame' });
        return;
      }

      const validated = wsFrameSchema.safeParse(parsedJson);
      if (!validated.success) {
        msgWindowCount += 1;
        if (msgWindowCount > WS_MSG_MAX_PER_WINDOW) {
          sendJson(ws, { type: 'error', code: 'RATE_LIMITED', message: 'WebSocket message rate limit exceeded' });
          return;
        }
        sendJson(ws, { type: 'error', code: 'INVALID_FRAME', message: 'Invalid signalling frame payload' });
        return;
      }

      const msg = validated.data;
      if (msg.type === 'transfer:chunk' || msg.type === 'transfer:chunk-ack') {
        chunkWindowCount += 1;
        if (chunkWindowCount > WS_CHUNK_MAX_PER_WINDOW) {
          sendJson(ws, {
            type: 'error',
            transferId: msg.transferId || null,
            code: 'RATE_LIMITED',
            message: 'WebSocket chunk stream rate limit exceeded',
          });
          return;
        }
      } else {
        msgWindowCount += 1;
        if (msgWindowCount > WS_MSG_MAX_PER_WINDOW) {
          sendJson(ws, {
            type: 'error',
            transferId: msg.transferId || null,
            code: 'RATE_LIMITED',
            message: 'WebSocket message rate limit exceeded',
          });
          return;
        }
      }
      if (msg.type === 'ping') {
        sendJson(ws, { type: 'pong', timestamp: Date.now() });
        return;
      }
      if (RELAY_TYPE_SET.has(msg.type)) {
        // Serialize relay processing per connection so chunks & transfer:complete stay strictly FIFO
        relayQueue = relayQueue
          .then(() => handleRelayMessage(sender, ws, msg))
          .catch((err) => {
            console.error(`[trustdrop-ws device=${sender.deviceId}] relay error:`, err.message);
            sendJson(ws, {
              type: 'error',
              transferId: msg.transferId || null,
              code: 'RELAY_ERROR',
              message: 'Failed to process signalling message',
            });
          });
      }
    });

    ws.on('close', () => {
      const set = deviceSockets.get(deviceId);
      if (set) {
        set.delete(ws);
        if (set.size === 0) {
          deviceSockets.delete(deviceId);
          const uSet = userOnlineDevices.get(userId);
          if (uSet) {
            uSet.delete(deviceId);
            if (uSet.size === 0) userOnlineDevices.delete(userId);
          }
          const closedAt = new Date().toISOString();
          db.run('UPDATE devices SET last_seen = $1 WHERE device_id = $2', [closedAt, deviceId]).catch(() => {});
          if (bus) {
            db.run('DELETE FROM ws_online_devices WHERE device_id = $1 AND server_id = $2', [deviceId, serverId]).catch(() => {});
            publishCluster({ kind: 'presence', deviceId, userId, online: false }).catch(() => {});
          }
          notifyPresenceChange(userId, deviceId, false).catch(() => {});
        }
      }
    });
  });

  const heartbeat = setInterval(() => {
    for (const client of wss.clients) {
      if (client.isAlive === false) {
        client.terminate();
        continue;
      }
      client.isAlive = false;
      client.ping();
    }
  }, 30_000);
  heartbeat.unref?.();

  async function handleUpgrade(req, socket, head) {
    try {
      const url = new URL(req.url || '/', 'http://localhost');
      if (url.pathname !== '/ws') {
        socket.write('HTTP/1.1 404 Not Found\r\n\r\n');
        socket.destroy();
        return;
      }
      const authHeader = req.headers.authorization || '';
      const headerToken = authHeader.startsWith('Bearer ') ? authHeader.slice(7).trim() : '';
      const token = headerToken || url.searchParams.get('token');
      const claims = verifyAccessToken(token, config.tokenSecret);
      if (!claims?.userId || !claims?.deviceId) {
        console.warn(`[trustdrop-ws] upgrade 401: invalid or expired token (hasToken=${Boolean(token)})`);
        socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n');
        socket.destroy();
        return;
      }
      if (claims.jti) {
        const revokedJwt = await db.get('SELECT jti FROM revoked_tokens WHERE jti = $1', [claims.jti]);
        if (revokedJwt) {
          console.warn(`[trustdrop-ws device=${claims.deviceId}] upgrade 401: revoked jti=${claims.jti}`);
          socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n');
          socket.destroy();
          return;
        }
      }
      const existingDevCount = deviceSockets.get(claims.deviceId)?.size || 0;
      const existingUserDevSet = userOnlineDevices.get(claims.userId);
      let existingUserSockets = 0;
      if (existingUserDevSet) {
        for (const dId of existingUserDevSet) {
          existingUserSockets += deviceSockets.get(dId)?.size || 0;
        }
      }
      if (existingDevCount >= MAX_SOCKETS_PER_DEVICE || existingUserSockets >= MAX_SOCKETS_PER_USER) {
        console.warn(
          `[trustdrop-ws device=${claims.deviceId}] upgrade 429: devSockets=${existingDevCount}, userSockets=${existingUserSockets}`,
        );
        socket.write('HTTP/1.1 429 Too Many Requests\r\n\r\n');
        socket.destroy();
        return;
      }
      const row = await db.get(
        `SELECT d.device_id, d.user_id, d.device_name, d.revoked_at, u.username, u.display_name
         FROM devices d JOIN users u ON u.user_id = d.user_id
         WHERE d.device_id = $1 AND d.user_id = $2`,
        [claims.deviceId, claims.userId],
      );
      if (!row || row.revoked_at !== null) {
        console.warn(
          `[trustdrop-ws device=${claims.deviceId}] upgrade 401: device missing or revoked (revoked_at=${row?.revoked_at ?? 'missing'})`,
        );
        socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n');
        socket.destroy();
        return;
      }
      wss.handleUpgrade(req, socket, head, (ws) => {
        wss.emit('connection', ws, {
          userId: row.user_id,
          deviceId: row.device_id,
          deviceName: row.device_name,
          username: row.username,
          displayName: row.display_name,
        });
      });
    } catch (err) {
      console.error('[trustdrop-ws] upgrade unexpected error:', err?.message || err);
      socket.destroy();
    }
  }

  async function close() {
    clearInterval(heartbeat);
    if (presenceRefreshTimer) clearInterval(presenceRefreshTimer);
    if (bus) {
      await db.run('DELETE FROM ws_online_devices WHERE server_id = $1', [serverId]).catch(() => {});
      await bus.close().catch(() => {});
      bus = null;
    }
    for (const client of wss.clients) {
      try {
        client.close();
      } catch {
        // ignore
      }
    }
    wss.close();
  }

  function getStats() {
    return {
      onlineDevices: onlineDeviceCount(),
      onlineUsers: userOnlineDevices.size,
      activeQuickTransfers: activeQuickTransfers.size,
      relayFramesForwarded,
      relayBytesForwarded,
    };
  }

  return {
    initCluster,
    handleUpgrade,
    isDeviceOnline,
    onlineDeviceCount,
    getStats,
    broadcastUserEvent,
    disconnectDevice,
    migrateDeviceSession,
    close,
  };
}
