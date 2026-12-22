import crypto from 'node:crypto';
import express from 'express';
import { z } from 'zod';
import { buildIceServers, generateRoomPhrase, isRealSha256Hash, newId, normalizeRoomPhrase } from '../security/crypto.js';

const MAX_TRANSFER_BYTES = 50 * 1024 * 1024 * 1024; // 50 GiB max single transfer metadata cap
const QUICK_DROP_TTL_MS = 10 * 60_000;

const quickSessionCreateSchema = z
  .object({
    role: z.enum(['receive', 'send']).optional().default('receive'),
    fileSummary: z
      .array(
        z.object({
          name: z.string().min(1).max(260),
          sizeBytes: z.number().int().min(0).max(MAX_TRANSFER_BYTES),
        }),
      )
      .max(50)
      .optional(),
  })
  .optional();

const historySchema = z
  .object({
    transferId: z.string().min(1).max(80).optional(),
    senderDeviceId: z.string().min(4),
    receiverDeviceId: z.string().min(4),
    quickToken: z.string().min(6).max(80).optional(),
    fileName: z.string().min(1).max(260),
    fileSizeBytes: z.number().int().min(0).max(MAX_TRANSFER_BYTES),
    sha256Hash: z.string().min(8).max(128),
    transferPath: z.enum(['LAN_DIRECT', 'WEBRTC_P2P', 'TURN_RELAY']),
    status: z.enum(['COMPLETED', 'FAILED', 'CANCELLED']),
    sha256Verified: z.boolean().default(false),
  })
  .refine(
    (p) => !p.sha256Verified || isRealSha256Hash(p.sha256Hash),
    { message: 'A real sha256Hash is required when sha256Verified is true' },
  );

export function createTransfersRouter({ config, db, requireAuth, hub }) {
  const router = express.Router();

  router.post('/transfers/quick-session', requireAuth, async (req, res, next) => {
    try {
      const parsedBody = quickSessionCreateSchema.safeParse(req.body || {});
      if (!parsedBody.success) {
        return res.status(400).json({ error: 'Invalid quick session payload', details: parsedBody.error.flatten() });
      }
      const role = parsedBody.data?.role || 'receive';
      const fileSummary = parsedBody.data?.fileSummary || null;
      const fileSummaryJson = fileSummary ? JSON.stringify(fileSummary) : null;
      const quickToken = `tdq_${crypto.randomBytes(12).toString('base64url')}`;
      const roomPhrase = generateRoomPhrase();
      const now = new Date();
      const expiresAt = new Date(now.getTime() + QUICK_DROP_TTL_MS).toISOString();

      await db.run(
        `INSERT INTO quick_drop_sessions (quick_token, room_phrase, role, file_summary_json, receiver_user_id, receiver_device_id, expires_at, created_at)
         VALUES ($1, $2, $3, $4, $5, $6, $7, $8)`,
        [quickToken, roomPhrase, role, fileSummaryJson, req.auth.userId, req.auth.deviceId, expiresAt, now.toISOString()],
      );
      db.run(
        'DELETE FROM quick_drop_sessions WHERE receiver_device_id = $1 AND expires_at < $2',
        [req.auth.deviceId, now.toISOString()],
      ).catch(() => {});

      const displayName = req.auth.user?.displayName || 'TrustDrop User';
      const deviceName = req.auth.device?.name || 'Device';
      const username = req.auth.user?.username || '';
      const qrPayload =
        `trustdrop://quick-drop/${quickToken}?name=${encodeURIComponent(displayName)}&device=${encodeURIComponent(deviceName)}`;

      return res.status(201).json({
        quickToken,
        roomPhrase,
        role,
        fileSummary,
        deviceId: req.auth.deviceId,
        deviceName,
        displayName,
        username,
        expiresAt,
        qrPayload,
      });
    } catch (err) {
      next(err);
    }
  });

  router.get('/transfers/quick-session/:quickToken', requireAuth, async (req, res, next) => {
    try {
      const rawLookup = String(req.params.quickToken || '').trim();
      if (rawLookup.length < 6 || rawLookup.length > 80) {
        return res.status(400).json({ error: 'Invalid Quick Transfer token' });
      }
      const normPhrase = normalizeRoomPhrase(rawLookup);
      const row = await db.get(
        `SELECT q.quick_token, q.room_phrase, q.role, q.file_summary_json, q.receiver_user_id, q.receiver_device_id, q.expires_at,
                u.display_name, u.username, d.device_name, d.revoked_at
         FROM quick_drop_sessions q
         JOIN users u ON u.user_id = q.receiver_user_id
         JOIN devices d ON d.device_id = q.receiver_device_id
         WHERE q.quick_token = $1 OR q.room_phrase = $2`,
        [rawLookup, normPhrase],
      );
      if (!row || row.revoked_at !== null) {
        return res.status(404).json({ error: 'Quick Transfer session not found or unavailable' });
      }
      if (new Date(row.expires_at).getTime() <= Date.now()) {
        await db.run('DELETE FROM quick_drop_sessions WHERE quick_token = $1', [row.quick_token]).catch(() => {});
        return res.status(410).json({ error: 'Quick Transfer QR expired. Ask receiver to show a fresh QR.' });
      }
      if (row.receiver_user_id !== req.auth.userId) {
        const blockCheck = await db.get(
          `SELECT status, transfer_permission FROM contacts
           WHERE owner_user_id = $1 AND contact_user_id = $2`,
          [row.receiver_user_id, req.auth.userId],
        );
        if (blockCheck && (blockCheck.status === 'BLOCKED' || blockCheck.transfer_permission === 'BLOCK')) {
          return res.status(403).json({ error: 'You are blocked by this user' });
        }
      }
      let fileSummary = null;
      if (row.file_summary_json) {
        try {
          fileSummary = JSON.parse(row.file_summary_json);
        } catch {
          fileSummary = null;
        }
      }
      return res.json({
        quickToken: row.quick_token,
        roomPhrase: row.room_phrase || null,
        role: row.role || 'receive',
        fileSummary,
        userId: row.receiver_user_id,
        displayName: row.display_name,
        username: row.username,
        deviceId: row.receiver_device_id,
        deviceName: row.device_name,
        isOnline: hub ? hub.isDeviceOnline(row.receiver_device_id) : true,
        expiresAt: row.expires_at,
      });
    } catch (err) {
      next(err);
    }
  });

  router.get('/ice-servers', requireAuth, (req, res) => {
    res.json({
      iceServers: buildIceServers(config, req.auth.userId),
      ttlSeconds: config.turnTtlSeconds,
    });
  });

  router.get('/transfers/history', requireAuth, async (req, res, next) => {
    try {
      let limit = 50;
      if (req.query.limit !== undefined) {
        const rawLimit = String(req.query.limit).trim();
        if (!/^\d+$/.test(rawLimit)) {
          return res.status(400).json({ error: 'Invalid limit parameter: must be a positive integer (1-200)' });
        }
        const parsedLimit = Number(rawLimit);
        if (parsedLimit < 1 || parsedLimit > 200) {
          return res.status(400).json({ error: 'Invalid limit parameter: must be between 1 and 200' });
        }
        limit = parsedLimit;
      }
      const scope = String(req.query.scope || '').trim().toLowerCase();
      const isDeviceOnly = scope === 'device';
      const whereClause = isDeviceOnly
        ? 'WHERE th.sender_device_id = $1 OR th.receiver_device_id = $2'
        : 'WHERE th.sender_user_id = $1 OR th.receiver_user_id = $2';
      const filterId = isDeviceOnly ? req.auth.deviceId : req.auth.userId;

      const rows = await db.all(
        `SELECT th.transfer_id, th.sender_user_id, th.receiver_user_id,
                th.sender_device_id, th.receiver_device_id,
                th.file_name, th.file_size_bytes, th.sha256_hash,
                th.transfer_path, th.status, th.sha256_verified, th.created_at,
                su.display_name AS sender_name, ru.display_name AS receiver_name,
                sd.device_name AS sender_device_name, rd.device_name AS receiver_device_name
         FROM transfer_history th
         LEFT JOIN users su ON su.user_id = th.sender_user_id
         LEFT JOIN users ru ON ru.user_id = th.receiver_user_id
         LEFT JOIN devices sd ON sd.device_id = th.sender_device_id
         LEFT JOIN devices rd ON rd.device_id = th.receiver_device_id
         ${whereClause}
         ORDER BY th.created_at DESC
         LIMIT $3`,
        [filterId, filterId, limit],
      );

      res.json({
        history: rows.map((r) => {
          const isSending = isDeviceOnly
            ? r.sender_device_id === req.auth.deviceId
            : r.sender_user_id === req.auth.userId;
          return {
            transferId: r.transfer_id,
            fileName: r.file_name,
            fileSizeBytes: Number(r.file_size_bytes),
            direction: isSending ? 'SENDING' : 'RECEIVING',
            peerName: isSending ? (r.receiver_name || 'Unknown') : (r.sender_name || 'Unknown'),
            deviceName: isSending
              ? (r.receiver_device_name || r.receiver_device_id)
              : (r.sender_device_name || r.sender_device_id),
            path: r.transfer_path,
            status: r.status,
            sha256Hash: r.sha256_hash,
            sha256Verified: Boolean(r.sha256_verified),
            timestamp: r.created_at,
          };
        }),
      });
    } catch (err) {
      next(err);
    }
  });

  router.post('/transfers/history', requireAuth, async (req, res, next) => {
    try {
      const parsed = historySchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid transfer history payload', details: parsed.error.flatten() });
      }
      const d = parsed.data;
      const senderDev = await db.get(
        'SELECT device_id, user_id, revoked_at FROM devices WHERE device_id = $1',
        [d.senderDeviceId],
      );
      const receiverDev = await db.get(
        'SELECT device_id, user_id, revoked_at FROM devices WHERE device_id = $1',
        [d.receiverDeviceId],
      );
      if (!senderDev || !receiverDev) {
        return res.status(404).json({ error: 'Sender or receiver device not found' });
      }
      if (senderDev.user_id !== req.auth.userId && receiverDev.user_id !== req.auth.userId) {
        return res.status(403).json({ error: 'Not authorized to log transfer for these devices' });
      }

      // Verify trusted relationship or valid Quick Drop session if between different users
      if (senderDev.user_id !== receiverDev.user_id) {
        let quickAuthorized = false;
        if (d.quickToken) {
          const quickRow = await db.get(
            `SELECT quick_token, receiver_device_id, expires_at FROM quick_drop_sessions
             WHERE quick_token = $1 AND (receiver_device_id = $2 OR (role = 'send' AND receiver_device_id = $3))`,
            [d.quickToken, receiverDev.device_id, senderDev.device_id],
          );
          if (quickRow && new Date(quickRow.expires_at).getTime() > Date.now()) {
            quickAuthorized = true;
          }
        }
        if (!quickAuthorized) {
          const contact = await db.get(
            `SELECT status, transfer_permission FROM contacts
             WHERE owner_user_id = $1 AND contact_user_id = $2`,
            [receiverDev.user_id, senderDev.user_id],
          );
          if (!contact || contact.status !== 'ACCEPTED' || contact.transfer_permission === 'BLOCK') {
            return res.status(403).json({ error: 'Transfer blocked: sender and receiver are not trusted contacts' });
          }
        }
      }

      const transferId = d.transferId?.trim() || newId('tx');
      const now = new Date().toISOString();
      const inserted = await db.run(
        `INSERT INTO transfer_history (
           transfer_id, sender_user_id, receiver_user_id,
           sender_device_id, receiver_device_id,
           file_name, file_size_bytes, sha256_hash,
           transfer_path, status, sha256_verified, created_at
         ) VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12)
         ON CONFLICT (transfer_id) DO NOTHING`,
        [
          transferId,
          senderDev.user_id,
          receiverDev.user_id,
          senderDev.device_id,
          receiverDev.device_id,
          d.fileName,
          d.fileSizeBytes,
          d.sha256Hash,
          d.transferPath,
          d.status,
          d.sha256Verified ? 1 : 0,
          now,
        ],
      );

      if (inserted.changes === 0) {
        return res.status(200).json({ transferId, deduplicated: true });
      }
      return res.status(201).json({ transferId, createdAt: now });
    } catch (err) {
      next(err);
    }
  });

  router.get('/notifications', requireAuth, async (req, res, next) => {
    try {
      const rows = await db.all(
        `SELECT notification_id, kind, title, body, related_contact_id, unread, created_at
         FROM notifications WHERE user_id = $1 ORDER BY created_at DESC LIMIT 60`,
        [req.auth.userId],
      );
      res.json({
        notifications: rows.map((n) => ({
          id: n.notification_id,
          kind: n.kind,
          title: n.title,
          body: n.body,
          relatedContactId: n.related_contact_id,
          unread: Boolean(n.unread),
          timestamp: n.created_at,
        })),
      });
    } catch (err) {
      next(err);
    }
  });

  router.post('/notifications/read-all', requireAuth, async (req, res, next) => {
    try {
      await db.run('UPDATE notifications SET unread = 0 WHERE user_id = $1', [req.auth.userId]);
      res.json({ markedRead: true });
    } catch (err) {
      next(err);
    }
  });

  return router;
}
