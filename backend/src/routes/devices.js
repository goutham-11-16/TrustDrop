import express from 'express';
import { z } from 'zod';
import { formatPublicKeyFingerprint, issueSessionTokens, newId } from '../security/crypto.js';

const createDeviceSchema = z.object({
  deviceName: z.string().min(1).max(80),
  deviceType: z.enum(['PHONE', 'ANDROID_TV', 'DESKTOP', 'WEB']),
  publicKey: z.string().min(16),
});

const renameDeviceSchema = z.object({
  deviceName: z.string().min(1).max(80),
});

const tvSessionSchema = z.object({
  tvName: z.string().min(1).max(80).default('Android TV'),
  publicKey: z.string().min(16),
  shared: z.boolean().default(true),
});

const tvClaimSchema = z.object({
  pairToken: z.string().min(6),
  tvName: z.string().min(1).max(80).optional(),
});

const shareTvDirectSchema = z.object({
  usernameOrCode: z.string().min(2).max(120),
});

const pushTokenSchema = z.object({
  fcmToken: z.string().min(16).max(512),
});

export function createDevicesRouter({ config, db, requireAuth, hub, fcm = null }) {
  const router = express.Router();

  function formatDeviceRow(d, currentDeviceId, isOwner = true) {
    const online = d.revoked_at === null && hub.isDeviceOnline(d.device_id);
    return {
      deviceId: d.device_id,
      name: d.device_name,
      type: d.device_type,
      isOnline: online,
      lastSeen: d.revoked_at ? 'Revoked' : online ? 'Online' : d.last_seen,
      registeredAt: d.created_at,
      publicKeyFingerprint: d.public_key_fingerprint,
      isCurrentDevice: d.device_id === currentDeviceId,
      isRevoked: d.revoked_at !== null,
      isOwner,
      isShared: !isOwner,
    };
  }

  router.get('/devices', requireAuth, async (req, res, next) => {
    try {
      const [ownedRows, sharedRows] = await Promise.all([
        db.all(
          `SELECT device_id, device_name, device_type, public_key_fingerprint, last_seen, created_at, revoked_at
           FROM devices WHERE user_id = $1 ORDER BY created_at ASC`,
          [req.auth.userId],
        ),
        db.all(
          `SELECT d.device_id, d.device_name, d.device_type, d.public_key_fingerprint, d.last_seen, d.created_at, d.revoked_at
           FROM shared_device_access s
           JOIN devices d ON d.device_id = s.device_id
           WHERE s.user_id = $1 AND d.user_id != $2 AND d.revoked_at IS NULL
           ORDER BY s.created_at ASC`,
          [req.auth.userId, req.auth.userId],
        ),
      ]);
      res.json({
        devices: [
          ...ownedRows.map((d) => formatDeviceRow(d, req.auth.deviceId, true)),
          ...sharedRows.map((d) => formatDeviceRow(d, req.auth.deviceId, false)),
        ],
      });
    } catch (err) {
      next(err);
    }
  });

  router.post('/devices/push-token', requireAuth, async (req, res, next) => {
    try {
      const parsed = pushTokenSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid FCM token payload' });
      }
      const now = new Date().toISOString();
      await db.run(
        `UPDATE devices SET fcm_token = $1, fcm_updated_at = $2 WHERE device_id = $3 AND user_id = $4 AND revoked_at IS NULL`,
        [parsed.data.fcmToken.trim(), now, req.auth.deviceId, req.auth.userId],
      );
      return res.json({
        registered: true,
        fcmConfigured: Boolean(fcm?.isConfigured),
        updatedAt: now,
      });
    } catch (err) {
      next(err);
    }
  });

  router.delete('/devices/push-token', requireAuth, async (req, res, next) => {
    try {
      await db.run(
        'UPDATE devices SET fcm_token = NULL, fcm_updated_at = NULL WHERE device_id = $1 AND user_id = $2',
        [req.auth.deviceId, req.auth.userId],
      );
      return res.json({ cleared: true });
    } catch (err) {
      next(err);
    }
  });

  router.post('/devices', requireAuth, async (req, res, next) => {
    try {
      const parsed = createDeviceSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid device payload', details: parsed.error.flatten() });
      }
      const now = new Date().toISOString();
      const deviceId = newId('dev');
      const fingerprint = formatPublicKeyFingerprint(parsed.data.publicKey);

      await db.run(
        `INSERT INTO devices (device_id, user_id, device_name, device_type, public_key, public_key_fingerprint, last_seen, created_at)
         VALUES ($1, $2, $3, $4, $5, $6, $7, $8)`,
        [
          deviceId,
          req.auth.userId,
          parsed.data.deviceName.trim(),
          parsed.data.deviceType,
          parsed.data.publicKey.trim(),
          fingerprint,
          now,
          now,
        ],
      );
      const session = await issueSessionTokens(db, config, req.auth.userId, deviceId);
      return res.status(201).json({
        token: session.token,
        refreshToken: session.refreshToken,
        expiresInSeconds: session.expiresInSeconds,
        device: {
          deviceId,
          name: parsed.data.deviceName.trim(),
          type: parsed.data.deviceType,
          isOnline: false,
          lastSeen: now,
          registeredAt: now,
          publicKeyFingerprint: fingerprint,
          isCurrentDevice: false,
          isRevoked: false,
        },
      });
    } catch (err) {
      next(err);
    }
  });

  // Unauthenticated Android TV starts a short-lived QR pairing session
  router.post('/devices/tv-pair/session', async (req, res, next) => {
    try {
      const parsed = tvSessionSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid TV pairing session payload' });
      }
      const pairToken = newId('tvpair');
      const tvDeviceId = newId('dev_tv');
      const now = new Date().toISOString();
      const expiresAt = new Date(Date.now() + 10 * 60 * 1000).toISOString();
      const isSharedFlag = parsed.data.shared ? 1 : 0;

      await db.run(
        `INSERT INTO tv_pair_sessions (pair_token, tv_name, tv_device_id, tv_public_key, is_shared, expires_at, created_at)
         VALUES ($1, $2, $3, $4, $5, $6, $7)`,
        [pairToken, parsed.data.tvName.trim(), tvDeviceId, parsed.data.publicKey.trim(), isSharedFlag, expiresAt, now],
      );

      return res.status(201).json({
        pairToken,
        tvDeviceId,
        shared: Boolean(parsed.data.shared),
        expiresAt,
        qrPayload: `trustdrop://pair-tv/${pairToken}?name=${encodeURIComponent(parsed.data.tvName.trim())}`,
      });
    } catch (err) {
      next(err);
    }
  });

  // TV polls until its pairToken is claimed by an authenticated phone (one-time token delivery + strict expiry)
  router.get('/devices/tv-pair/session/:pairToken', async (req, res, next) => {
    try {
      const session = await db.get(
        `SELECT pair_token, tv_name, tv_device_id, claimed_by_user_id, claimed_at, delivered_at, expires_at
         FROM tv_pair_sessions WHERE pair_token = $1`,
        [req.params.pairToken],
      );
      if (!session) {
        return res.status(404).json({ error: 'TV pairing session not found' });
      }
      const now = new Date().toISOString();
      if (new Date(session.expires_at).getTime() < Date.now()) {
        return res.status(410).json({ status: 'EXPIRED', error: 'TV pairing session expired' });
      }
      if (!session.claimed_by_user_id) {
        return res.json({ status: 'PENDING' });
      }
      if (session.delivered_at !== null) {
        return res.status(410).json({ status: 'CONSUMED', error: 'Pairing token has already been retrieved' });
      }

      const consume = await db.run(
        `UPDATE tv_pair_sessions
         SET delivered_at = $1
         WHERE pair_token = $2 AND claimed_by_user_id IS NOT NULL AND delivered_at IS NULL AND expires_at >= $3`,
        [now, session.pair_token, now],
      );
      if (consume.changes !== 1) {
        return res.status(410).json({ status: 'CONSUMED', error: 'Pairing token already consumed or expired' });
      }

      const dev = await db.get(
        'SELECT revoked_at FROM devices WHERE device_id = $1 AND user_id = $2',
        [session.tv_device_id, session.claimed_by_user_id],
      );
      if (!dev || dev.revoked_at !== null) {
        return res.status(401).json({ error: 'Device unavailable or revoked' });
      }

      const issued = await issueSessionTokens(db, config, session.claimed_by_user_id, session.tv_device_id);
      return res.json({
        status: 'PAIRED',
        userId: session.claimed_by_user_id,
        deviceId: session.tv_device_id,
        tvName: session.tv_name,
        token: issued.token,
        refreshToken: issued.refreshToken,
        expiresInSeconds: issued.expiresInSeconds,
      });
    } catch (err) {
      next(err);
    }
  });

  // Phone claims the TV QR code (1st user becomes owner; additional users join as shared TV members)
  router.post('/devices/tv-pair/claim', requireAuth, async (req, res, next) => {
    try {
      const parsed = tvClaimSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid TV claim payload' });
      }
      const session = await db.get(
        `SELECT pair_token, tv_name, tv_device_id, tv_public_key, is_shared, claimed_by_user_id, expires_at
         FROM tv_pair_sessions WHERE pair_token = $1`,
        [parsed.data.pairToken],
      );
      if (!session) {
        return res.status(404).json({ error: 'Pairing QR session not found' });
      }
      if (new Date(session.expires_at).getTime() < Date.now()) {
        return res.status(410).json({ error: 'Pairing QR expired' });
      }

      const now = new Date().toISOString();
      if (session.claimed_by_user_id) {
        const existingTv = await db.get(
          `SELECT device_id, user_id, device_name, device_type, public_key_fingerprint, last_seen, created_at, revoked_at
           FROM devices WHERE device_id = $1`,
          [session.tv_device_id],
        );
        if (!existingTv || existingTv.revoked_at !== null) {
          return res.status(410).json({ error: 'Paired TV has been removed or revoked' });
        }
        if (session.claimed_by_user_id === req.auth.userId || existingTv.user_id === req.auth.userId) {
          return res.json({ device: formatDeviceRow(existingTv, req.auth.deviceId, true) });
        }
        if (session.is_shared === 0) {
          return res.status(409).json({ error: 'Pairing QR already claimed' });
        }

        await db.run(
          `INSERT INTO shared_device_access (device_id, user_id, granted_by_user_id, role, created_at)
           VALUES ($1, $2, $3, 'MEMBER', $4)
           ON CONFLICT (device_id, user_id) DO NOTHING`,
          [existingTv.device_id, req.auth.userId, existingTv.user_id, now],
        );
        return res.json({ device: formatDeviceRow(existingTv, req.auth.deviceId, false) });
      }

      const finalName = (parsed.data.tvName || session.tv_name).trim();
      const fingerprint = formatPublicKeyFingerprint(session.tv_public_key);

      const claimed = await db.transaction(async (tx) => {
        const resClaim = await tx.run(
          `UPDATE tv_pair_sessions SET tv_name = $1, claimed_by_user_id = $2, claimed_at = $3
           WHERE pair_token = $4 AND claimed_by_user_id IS NULL AND expires_at >= $5`,
          [finalName, req.auth.userId, now, session.pair_token, now],
        );
        if (resClaim.changes !== 1) return false;
        await tx.run(
          `INSERT INTO devices (device_id, user_id, device_name, device_type, public_key, public_key_fingerprint, last_seen, created_at)
           VALUES ($1, $2, $3, $4, $5, $6, $7, $8)`,
          [session.tv_device_id, req.auth.userId, finalName, 'ANDROID_TV', session.tv_public_key, fingerprint, now, now],
        );
        return true;
      });

      if (!claimed) {
        return res.status(409).json({ error: 'Pairing QR already claimed or expired' });
      }

      return res.json({
        device: {
          deviceId: session.tv_device_id,
          name: finalName,
          type: 'ANDROID_TV',
          isOnline: false,
          lastSeen: 'Paired via QR',
          registeredAt: now,
          publicKeyFingerprint: fingerprint,
          isCurrentDevice: false,
          isRevoked: false,
          isOwner: true,
          isShared: false,
        },
      });
    } catch (err) {
      next(err);
    }
  });

  // Owner creates a 10-min Share QR token for an already-paired TV so household members can add it
  router.post('/devices/:deviceId/share-session', requireAuth, async (req, res, next) => {
    try {
      const dev = await db.get(
        `SELECT device_id, user_id, device_name, device_type, public_key, revoked_at
         FROM devices WHERE device_id = $1 AND user_id = $2`,
        [req.params.deviceId, req.auth.userId],
      );
      if (!dev || dev.revoked_at !== null) {
        return res.status(404).json({ error: 'Active owned device not found' });
      }
      const pairToken = newId('tvpair');
      const now = new Date().toISOString();
      const expiresAt = new Date(Date.now() + 10 * 60 * 1000).toISOString();
      await db.run(
        `INSERT INTO tv_pair_sessions
           (pair_token, tv_name, tv_device_id, tv_public_key, is_shared, claimed_by_user_id, claimed_at, delivered_at, expires_at, created_at)
         VALUES ($1, $2, $3, $4, 1, $5, $6, $7, $8, $9)`,
        [pairToken, dev.device_name, dev.device_id, dev.public_key, req.auth.userId, now, now, expiresAt, now],
      );
      return res.status(201).json({
        pairToken,
        deviceId: dev.device_id,
        expiresAt,
        qrPayload: `trustdrop://pair-tv/${pairToken}?name=${encodeURIComponent(dev.device_name)}`,
      });
    } catch (err) {
      next(err);
    }
  });

  // Owner grants shared access directly by @username or invite code
  router.post('/devices/:deviceId/share', requireAuth, async (req, res, next) => {
    try {
      const parsed = shareTvDirectSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Provide a valid @username or invite code' });
      }
      const dev = await db.get(
        `SELECT device_id, user_id, revoked_at FROM devices WHERE device_id = $1 AND user_id = $2`,
        [req.params.deviceId, req.auth.userId],
      );
      if (!dev || dev.revoked_at !== null) {
        return res.status(404).json({ error: 'Active owned device not found' });
      }
      const raw = parsed.data.usernameOrCode.trim();
      const normUser = raw.startsWith('@') ? raw.toLowerCase() : `@${raw.toLowerCase()}`;
      const targetUser = await db.get(
        `SELECT user_id, username, display_name FROM users
         WHERE username_lower = $1 OR invite_code = $2 OR user_id = $3`,
        [normUser, raw.toUpperCase(), raw],
      );
      if (!targetUser) {
        return res.status(404).json({ error: 'No TrustDrop user matches that handle or code' });
      }
      if (targetUser.user_id === req.auth.userId) {
        return res.status(400).json({ error: 'You already own this device' });
      }
      const now = new Date().toISOString();
      await db.run(
        `INSERT INTO shared_device_access (device_id, user_id, granted_by_user_id, role, created_at)
         VALUES ($1, $2, $3, 'MEMBER', $4)
         ON CONFLICT (device_id, user_id) DO NOTHING`,
        [dev.device_id, targetUser.user_id, req.auth.userId, now],
      );
      return res.status(201).json({
        sharedMember: {
          userId: targetUser.user_id,
          username: targetUser.username,
          displayName: targetUser.display_name,
          role: 'MEMBER',
          createdAt: now,
        },
      });
    } catch (err) {
      next(err);
    }
  });

  router.get('/devices/:deviceId/shared', requireAuth, async (req, res, next) => {
    try {
      const dev = await db.get(
        'SELECT device_id, user_id FROM devices WHERE device_id = $1',
        [req.params.deviceId],
      );
      if (!dev) {
        return res.status(404).json({ error: 'Device not found' });
      }
      const isMember = await db.get(
        'SELECT user_id FROM shared_device_access WHERE device_id = $1 AND user_id = $2',
        [dev.device_id, req.auth.userId],
      );
      if (dev.user_id !== req.auth.userId && !isMember) {
        return res.status(403).json({ error: 'Not authorized to inspect device sharing' });
      }
      const rows = await db.all(
        `SELECT u.user_id, u.username, u.display_name, s.role, s.created_at
         FROM shared_device_access s
         JOIN users u ON u.user_id = s.user_id
         WHERE s.device_id = $1
         ORDER BY s.created_at ASC`,
        [dev.device_id],
      );
      return res.json({
        sharedMembers: rows.map((r) => ({
          userId: r.user_id,
          username: r.username,
          displayName: r.display_name,
          role: r.role,
          createdAt: r.created_at,
        })),
      });
    } catch (err) {
      next(err);
    }
  });

  router.delete('/devices/:deviceId/shared/:targetUserId', requireAuth, async (req, res, next) => {
    try {
      const dev = await db.get(
        'SELECT device_id, user_id FROM devices WHERE device_id = $1',
        [req.params.deviceId],
      );
      if (!dev) {
        return res.status(404).json({ error: 'Device not found' });
      }
      if (dev.user_id !== req.auth.userId && req.params.targetUserId !== req.auth.userId) {
        return res.status(403).json({ error: 'Only the device owner can remove another shared user' });
      }
      const del = await db.run(
        'DELETE FROM shared_device_access WHERE device_id = $1 AND user_id = $2',
        [dev.device_id, req.params.targetUserId],
      );
      if (del.changes === 0) {
        return res.status(404).json({ error: 'Shared access entry not found' });
      }
      return res.json({ deleted: true, deviceId: dev.device_id, userId: req.params.targetUserId });
    } catch (err) {
      next(err);
    }
  });

  router.patch('/devices/:deviceId', requireAuth, async (req, res, next) => {
    try {
      const parsed = renameDeviceSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid device name' });
      }
      const existing = await db.get(
        'SELECT device_id FROM devices WHERE device_id = $1 AND user_id = $2',
        [req.params.deviceId, req.auth.userId],
      );
      if (!existing) {
        return res.status(404).json({ error: 'Device not found' });
      }
      await db.run(
        'UPDATE devices SET device_name = $1 WHERE device_id = $2',
        [parsed.data.deviceName.trim(), existing.device_id],
      );
      return res.json({ deviceId: existing.device_id, name: parsed.data.deviceName.trim() });
    } catch (err) {
      next(err);
    }
  });

  router.post('/devices/:deviceId/revoke', requireAuth, async (req, res, next) => {
    try {
      const existing = await db.get(
        'SELECT device_id, revoked_at FROM devices WHERE device_id = $1 AND user_id = $2',
        [req.params.deviceId, req.auth.userId],
      );
      if (!existing) {
        return res.status(404).json({ error: 'Device not found' });
      }
      if (existing.device_id === req.auth.deviceId) {
        return res.status(400).json({ error: 'Cannot revoke the currently active device session' });
      }
      const now = new Date().toISOString();
      await db.transaction(async (tx) => {
        await tx.run('UPDATE devices SET revoked_at = $1 WHERE device_id = $2', [now, existing.device_id]);
        await tx.run(
          'UPDATE refresh_tokens SET revoked_at = $1 WHERE device_id = $2 AND revoked_at IS NULL',
          [now, existing.device_id],
        );
      });
      hub.disconnectDevice(existing.device_id, 'Device access revoked');
      return res.json({ deviceId: existing.device_id, revokedAt: now });
    } catch (err) {
      next(err);
    }
  });

  router.delete('/devices/:deviceId', requireAuth, async (req, res, next) => {
    try {
      if (req.params.deviceId === req.auth.deviceId) {
        return res.status(400).json({ error: 'Cannot remove current active device' });
      }
      const resDel = await db.run(
        'DELETE FROM devices WHERE device_id = $1 AND user_id = $2',
        [req.params.deviceId, req.auth.userId],
      );
      if (resDel.changes > 0) {
        hub.disconnectDevice(req.params.deviceId, 'Device removed');
        return res.json({ deleted: true, deviceId: req.params.deviceId });
      }
      const leftShared = await db.run(
        'DELETE FROM shared_device_access WHERE device_id = $1 AND user_id = $2',
        [req.params.deviceId, req.auth.userId],
      );
      if (leftShared.changes === 0) {
        return res.status(404).json({ error: 'Device not found' });
      }
      return res.json({ deleted: true, leftShared: true, deviceId: req.params.deviceId });
    } catch (err) {
      next(err);
    }
  });

  return router;
}
