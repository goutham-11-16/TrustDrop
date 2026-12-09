import { WebSocketServer } from 'ws';
import { z } from 'zod';
import { isRealSha256Hash, newId, verifyAccessToken } from '../security/crypto.js';

const RELAY_TYPES = [
  'transfer:offer',
  'transfer:accept',
  'transfer:reject',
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
  })
  .passthrough();

const chunkPayloadSchema = z
  .object({
    index: z.number().int().min(0),
    totalChunks: z.number().int().min(1),
    dataB64: z.string().max(115_000),
  })
  .passthrough();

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

export function createSignalingHub({ config, db }) {
  const wss = new WebSocketServer({ noServer: true, maxPayload: WS_MAX_PAYLOAD_BYTES });
  const deviceSockets = new Map(); // deviceId -> Set<WebSocket>
  const userOnlineDevices = new Map(); // userId -> Set<deviceId>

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

  function isDeviceOnline(deviceId) {
    const set = deviceSockets.get(deviceId);
    return Boolean(set && set.size > 0);
  }

  function onlineDeviceCount() {
    let count = 0;
    for (const set of deviceSockets.values()) {
      if (set.size > 0) count += 1;
    }
    return count;
  }

  function broadcastUserEvent(userId, payload, excludeDeviceId = null) {
    const devs = userOnlineDevices.get(userId);
    if (!devs) return;
    for (const devId of devs) {
      if (excludeDeviceId && devId === excludeDeviceId) continue;
      const sockets = deviceSockets.get(devId);
      if (!sockets) continue;
      for (const ws of sockets) {
        sendJson(ws, payload);
      }
    }
  }

  function sendToDevice(deviceId, payload) {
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
  }

  function disconnectDevice(deviceId, reason = 'Session closed') {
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

  async function checkTrustPolicy(senderUserId, receiverUserId) {
    if (senderUserId === receiverUserId) {
      return { allowed: true, autoAcceptHint: true };
    }
    const receiverView = await db.get(
      `SELECT status, transfer_permission FROM contacts
       WHERE owner_user_id = $1 AND contact_user_id = $2`,
      [receiverUserId, senderUserId],
    );
    if (!receiverView || receiverView.status !== 'ACCEPTED' || receiverView.transfer_permission === 'BLOCK') {
      return { allowed: false, autoAcceptHint: false };
    }
    const senderView = await db.get(
      `SELECT status FROM contacts WHERE owner_user_id = $1 AND contact_user_id = $2`,
      [senderUserId, receiverUserId],
    );
    if (!senderView || senderView.status !== 'ACCEPTED') {
      return { allowed: false, autoAcceptHint: false };
    }
    return {
      allowed: true,
      autoAcceptHint: receiverView.transfer_permission === 'ALWAYS_ACCEPT',
    };
  }

  async function handleRelayMessage(sender, ws, msg) {
    const targetDeviceId = typeof msg.targetDeviceId === 'string' ? msg.targetDeviceId.trim() : '';
    if (!targetDeviceId) {
      return sendJson(ws, { type: 'error', code: 'MISSING_TARGET', message: 'targetDeviceId is required' });
    }

    const senderDev = await db.get('SELECT revoked_at FROM devices WHERE device_id = $1', [sender.deviceId]);
    if (!senderDev || senderDev.revoked_at !== null) {
      disconnectDevice(sender.deviceId, 'Device revoked');
      return;
    }

    const targetDev = await db.get(
      `SELECT device_id, user_id, revoked_at FROM devices WHERE device_id = $1`,
      [targetDeviceId],
    );
    if (!targetDev || targetDev.revoked_at !== null) {
      return sendJson(ws, {
        type: 'error',
        code: 'TARGET_UNAVAILABLE',
        message: 'Target device does not exist or has been revoked',
      });
    }

    const policy = await checkTrustPolicy(sender.userId, targetDev.user_id);
    if (!policy.allowed) {
      return sendJson(ws, {
        type: 'error',
        code: 'TRUST_DENIED',
        message: 'Signalling blocked: peer is not an accepted trusted contact',
      });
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
        return sendJson(ws, { type: 'error', code: 'INVALID_PAYLOAD', message: 'Invalid transfer:offer payload' });
      }
    } else if (msg.type === 'transfer:chunk') {
      const check = chunkPayloadSchema.safeParse(msg.payload);
      if (!check.success) {
        return sendJson(ws, { type: 'error', code: 'INVALID_PAYLOAD', message: 'Invalid transfer:chunk payload' });
      }
    } else if (msg.type === 'transfer:complete') {
      const check = completePayloadSchema.safeParse(msg.payload);
      if (!check.success) {
        return sendJson(ws, { type: 'error', code: 'INVALID_PAYLOAD', message: 'Invalid transfer:complete payload' });
      }
    }

    const delivered = sendToDevice(targetDeviceId, envelope);
    if (!delivered) {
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
          targetDev.user_id,
          sender.deviceId,
          targetDev.device_id,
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

    sendJson(ws, {
      type: 'session:ready',
      userId,
      deviceId,
      serverTime: now,
    });

    if (!wasOnline) {
      notifyPresenceChange(userId, deviceId, true).catch(() => {});
    }

    ws.isAlive = true;
    ws.on('pong', () => {
      ws.isAlive = true;
    });

    let msgWindowStart = Date.now();
    let msgWindowCount = 0;

    ws.on('message', async (raw) => {
      const nowMs = Date.now();
      if (nowMs - msgWindowStart > WS_MSG_WINDOW_MS) {
        msgWindowStart = nowMs;
        msgWindowCount = 0;
      }
      msgWindowCount += 1;
      if (msgWindowCount > WS_MSG_MAX_PER_WINDOW) {
        sendJson(ws, { type: 'error', code: 'RATE_LIMITED', message: 'WebSocket message rate limit exceeded' });
        return;
      }

      let parsedJson;
      try {
        parsedJson = JSON.parse(raw.toString('utf8'));
      } catch {
        sendJson(ws, { type: 'error', code: 'BAD_JSON', message: 'Invalid JSON frame' });
        return;
      }

      const validated = wsFrameSchema.safeParse(parsedJson);
      if (!validated.success) {
        sendJson(ws, { type: 'error', code: 'INVALID_FRAME', message: 'Invalid signalling frame payload' });
        return;
      }

      const msg = validated.data;
      if (msg.type === 'ping') {
        sendJson(ws, { type: 'pong', timestamp: Date.now() });
        return;
      }
      if (RELAY_TYPE_SET.has(msg.type)) {
        try {
          await handleRelayMessage(sender, ws, msg);
        } catch (err) {
          console.error(`[trustdrop-ws device=${sender.deviceId}] relay error:`, err.message);
          sendJson(ws, { type: 'error', code: 'RELAY_ERROR', message: 'Failed to process signalling message' });
        }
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
        socket.write('HTTP/1.1 401 Unauthorized\r\n\r\n');
        socket.destroy();
        return;
      }
      if (claims.jti) {
        const revokedJwt = await db.get('SELECT jti FROM revoked_tokens WHERE jti = $1', [claims.jti]);
        if (revokedJwt) {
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
    } catch {
      socket.destroy();
    }
  }

  function close() {
    clearInterval(heartbeat);
    for (const client of wss.clients) {
      try {
        client.close();
      } catch {
        // ignore
      }
    }
    wss.close();
  }

  return {
    handleUpgrade,
    isDeviceOnline,
    onlineDeviceCount,
    broadcastUserEvent,
    disconnectDevice,
    close,
  };
}
