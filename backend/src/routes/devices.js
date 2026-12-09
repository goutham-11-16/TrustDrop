import express from 'express';
import { z } from 'zod';
import { formatPublicKeyFingerprint, issueSessionTokens, newId } from '../security/crypto.js';

const createDeviceSchema = z.object({
  deviceName: z.string().min(1).max(80),
  deviceType: z.enum(['PHONE', 'ANDROID_TV', 'DESKTOP']),
  publicKey: z.string().min(16),
});

const renameDeviceSchema = z.object({
  deviceName: z.string().min(1).max(80),
});

const tvSessionSchema = z.object({
  tvName: z.string().min(1).max(80).default('Android TV'),
  publicKey: z.string().min(16),
});

const tvClaimSchema = z.object({
  pairToken: z.string().min(6),
  tvName: z.string().min(1).max(80).optional(),
});

export function createDevicesRouter({ config, db, requireAuth, hub }) {
  const router = express.Router();

  router.get('/devices', requireAuth, async (req, res, next) => {
    try {
      const rows = await db.all(
        `SELECT device_id, device_name, device_type, public_key_fingerprint, last_seen, created_at, revoked_at
         FROM devices WHERE user_id = $1 ORDER BY created_at ASC`,
        [req.auth.userId],
      );
      res.json({
        devices: rows.map((d) => ({
          deviceId: d.device_id,
          name: d.device_name,
          type: d.device_type,
          isOnline: d.revoked_at === null && hub.isDeviceOnline(d.device_id),
          lastSeen: d.revoked_at ? 'Revoked' : d.last_seen,
          registeredAt: d.created_at,
          publicKeyFingerprint: d.public_key_fingerprint,
          isCurrentDevice: d.device_id === req.auth.deviceId,
          isRevoked: d.revoked_at !== null,
        })),
      });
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

      await db.run(
        `INSERT INTO tv_pair_sessions (pair_token, tv_name, tv_device_id, tv_public_key, expires_at, created_at)
         VALUES ($1, $2, $3, $4, $5, $6)`,
        [pairToken, parsed.data.tvName.trim(), tvDeviceId, parsed.data.publicKey.trim(), expiresAt, now],
      );

      return res.status(201).json({
        pairToken,
        tvDeviceId,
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

  // Phone claims the TV QR code
  router.post('/devices/tv-pair/claim', requireAuth, async (req, res, next) => {
    try {
      const parsed = tvClaimSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid TV claim payload' });
      }
      const session = await db.get(
        `SELECT pair_token, tv_name, tv_device_id, tv_public_key, claimed_by_user_id, expires_at
         FROM tv_pair_sessions WHERE pair_token = $1`,
        [parsed.data.pairToken],
      );
      if (!session) {
        return res.status(404).json({ error: 'Pairing QR session not found' });
      }
      if (session.claimed_by_user_id) {
        return res.status(409).json({ error: 'Pairing QR already claimed' });
      }
      if (new Date(session.expires_at).getTime() < Date.now()) {
        return res.status(410).json({ error: 'Pairing QR expired' });
      }

      const finalName = (parsed.data.tvName || session.tv_name).trim();
      const fingerprint = formatPublicKeyFingerprint(session.tv_public_key);
      const now = new Date().toISOString();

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
        },
      });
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
      if (resDel.changes === 0) {
        return res.status(404).json({ error: 'Device not found' });
      }
      hub.disconnectDevice(req.params.deviceId, 'Device removed');
      return res.json({ deleted: true, deviceId: req.params.deviceId });
    } catch (err) {
      next(err);
    }
  });

  return router;
}
