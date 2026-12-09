import express from 'express';
import { z } from 'zod';
import { buildIceServers, isRealSha256Hash, newId } from '../security/crypto.js';

const MAX_TRANSFER_BYTES = 50 * 1024 * 1024 * 1024; // 50 GiB max single transfer metadata cap

const historySchema = z
  .object({
    transferId: z.string().min(1).max(80).optional(),
    senderDeviceId: z.string().min(4),
    receiverDeviceId: z.string().min(4),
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

export function createTransfersRouter({ config, db, requireAuth }) {
  const router = express.Router();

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
         WHERE th.sender_user_id = $1 OR th.receiver_user_id = $2
         ORDER BY th.created_at DESC
         LIMIT $3`,
        [req.auth.userId, req.auth.userId, limit],
      );

      res.json({
        history: rows.map((r) => {
          const isSending = r.sender_user_id === req.auth.userId;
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

      // Verify trusted relationship if between different users
      if (senderDev.user_id !== receiverDev.user_id) {
        const contact = await db.get(
          `SELECT status, transfer_permission FROM contacts
           WHERE owner_user_id = $1 AND contact_user_id = $2`,
          [receiverDev.user_id, senderDev.user_id],
        );
        if (!contact || contact.status !== 'ACCEPTED' || contact.transfer_permission === 'BLOCK') {
          return res.status(403).json({ error: 'Transfer blocked: sender and receiver are not trusted contacts' });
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
