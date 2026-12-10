import crypto from 'node:crypto';
import express from 'express';
import { z } from 'zod';
import {
  formatPublicKeyFingerprint,
  generateInviteCode,
  generateRandomUsername,
  hashToken,
  issueSessionTokens,
  isValidUsername,
  newId,
  normalizeUsername,
  verifyDeviceSignature,
} from '../security/crypto.js';

const refreshSchema = z.object({
  refreshToken: z.string().min(12).max(256),
});

const registerSchema = z.object({
  username: z.string().min(3).max(30),
  displayName: z.string().min(1).max(60),
  deviceName: z.string().min(1).max(80).default('Android Phone'),
  deviceType: z.enum(['PHONE', 'ANDROID_TV', 'DESKTOP']).default('PHONE'),
  publicKey: z.string().min(16),
});

const challengeSchema = z.object({
  deviceId: z.string().min(4),
});

const verifyChallengeSchema = z.object({
  challengeId: z.string().min(4),
  signature: z.string().min(16),
});

const profilePatchSchema = z.object({
  username: z.string().min(3).max(30).optional(),
  displayName: z.string().min(1).max(60).optional(),
});

export function createAuthRouter({ config, db, requireAuth, hub }) {
  const router = express.Router();

  router.get('/usernames/check', async (req, res, next) => {
    try {
      const normalized = normalizeUsername(req.query.username || '');
      if (!isValidUsername(normalized)) {
        return res.json({
          normalized,
          valid: false,
          available: false,
          reason: 'Username must be 3-24 characters using a-z, 0-9, _ or .',
        });
      }
      const existing = await db.get(
        'SELECT user_id FROM users WHERE username_lower = $1',
        [normalized],
      );
      return res.json({
        normalized,
        valid: true,
        available: !existing,
      });
    } catch (err) {
      next(err);
    }
  });

  router.get('/usernames/suggest', async (_req, res, next) => {
    try {
      for (let i = 0; i < 8; i++) {
        const candidate = generateRandomUsername();
        const existing = await db.get('SELECT user_id FROM users WHERE username_lower = $1', [candidate]);
        if (!existing) {
          return res.json({ username: candidate });
        }
      }
      return res.json({ username: `@trust_${crypto.randomInt(10000, 99999)}` });
    } catch (err) {
      next(err);
    }
  });

  router.post('/auth/register', async (req, res, next) => {
    try {
      const parsed = registerSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid registration payload', details: parsed.error.flatten() });
      }
      const { displayName, deviceName, deviceType, publicKey } = parsed.data;
      const username = normalizeUsername(parsed.data.username);
      if (!isValidUsername(username)) {
        return res.status(400).json({ error: 'Invalid username format (use 3-24 chars: a-z, 0-9, _, .)' });
      }

      const taken = await db.get('SELECT user_id FROM users WHERE username_lower = $1', [username]);
      if (taken) {
        return res.status(409).json({ error: 'Username is already taken' });
      }

      const now = new Date().toISOString();
      const userId = newId('td_usr');
      const deviceId = newId('dev');
      const fingerprint = formatPublicKeyFingerprint(publicKey);

      let inviteCode = generateInviteCode();
      for (let i = 0; i < 5; i++) {
        const clash = await db.get('SELECT user_id FROM users WHERE invite_code = $1', [inviteCode]);
        if (!clash) break;
        inviteCode = generateInviteCode();
      }

      const session = await db.transaction(async (tx) => {
        await tx.run(
          `INSERT INTO users (user_id, username, username_lower, display_name, invite_code, created_at, updated_at)
           VALUES ($1, $2, $3, $4, $5, $6, $7)`,
          [userId, username, username, displayName.trim(), inviteCode, now, now],
        );
        await tx.run(
          `INSERT INTO devices (device_id, user_id, device_name, device_type, public_key, public_key_fingerprint, last_seen, created_at)
           VALUES ($1, $2, $3, $4, $5, $6, $7, $8)`,
          [deviceId, userId, deviceName.trim(), deviceType, publicKey.trim(), fingerprint, now, now],
        );
        await tx.run(
          `INSERT INTO notifications (notification_id, user_id, kind, title, body, unread, created_at)
           VALUES ($1, $2, $3, $4, $5, $6, $7)`,
          [
            newId('notif'),
            userId,
            'DEVICE_ALERT',
            'Device registered with Keystore identity',
            `${deviceName.trim()} (${deviceType}) added to your TrustDrop account.`,
            1,
            now,
          ],
        );
        return issueSessionTokens(tx, config, userId, deviceId);
      });

      return res.status(201).json({
        token: session.token,
        refreshToken: session.refreshToken,
        expiresInSeconds: session.expiresInSeconds,
        user: {
          userId,
          username,
          displayName: displayName.trim(),
          inviteCode,
          createdAt: now,
        },
        device: {
          deviceId,
          name: deviceName.trim(),
          type: deviceType,
          isOnline: false,
          lastSeen: now,
          registeredAt: now,
          publicKeyFingerprint: fingerprint,
          isCurrentDevice: true,
          isRevoked: false,
        },
      });
    } catch (err) {
      next(err);
    }
  });

  router.post('/auth/challenge', async (req, res, next) => {
    try {
      const parsed = challengeSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid challenge request' });
      }
      const device = await db.get(
        'SELECT device_id, user_id, revoked_at FROM devices WHERE device_id = $1',
        [parsed.data.deviceId],
      );
      if (!device || device.revoked_at !== null) {
        return res.status(401).json({ error: 'Device not found or revoked' });
      }
      const challengeId = newId('chal');
      const nonce = crypto.randomBytes(32).toString('base64url');
      const expiresAt = new Date(Date.now() + 5 * 60 * 1000).toISOString();
      await db.run(
        `INSERT INTO auth_challenges (challenge_id, user_id, device_id, nonce, expires_at)
         VALUES ($1, $2, $3, $4, $5)`,
        [challengeId, device.user_id, device.device_id, nonce, expiresAt],
      );
      return res.json({ challengeId, nonce, expiresAt });
    } catch (err) {
      next(err);
    }
  });

  router.post('/auth/verify', async (req, res, next) => {
    try {
      const parsed = verifyChallengeSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid verify payload' });
      }
      const row = await db.get(
        `SELECT c.challenge_id, c.nonce, c.expires_at, c.used_at,
                d.device_id, d.user_id, d.device_name, d.device_type, d.public_key,
                d.public_key_fingerprint, d.created_at AS device_created_at, d.revoked_at,
                u.username, u.display_name, u.invite_code, u.created_at AS user_created_at
         FROM auth_challenges c
         JOIN devices d ON d.device_id = c.device_id
         JOIN users u ON u.user_id = c.user_id
         WHERE c.challenge_id = $1`,
        [parsed.data.challengeId],
      );
      if (!row || row.used_at !== null || row.revoked_at !== null) {
        return res.status(401).json({ error: 'Challenge invalid, already used, or device revoked' });
      }
      if (new Date(row.expires_at).getTime() < Date.now()) {
        return res.status(401).json({ error: 'Challenge expired' });
      }
      const verified = verifyDeviceSignature(row.public_key, row.nonce, parsed.data.signature);
      if (!verified) {
        return res.status(401).json({ error: 'Signature verification failed' });
      }
      const now = new Date().toISOString();
      const consume = await db.run(
        'UPDATE auth_challenges SET used_at = $1 WHERE challenge_id = $2 AND used_at IS NULL',
        [now, row.challenge_id],
      );
      if (consume.changes !== 1) {
        return res.status(401).json({ error: 'Challenge already used' });
      }
      await db.run('UPDATE devices SET last_seen = $1 WHERE device_id = $2', [now, row.device_id]);

      const session = await issueSessionTokens(db, config, row.user_id, row.device_id);
      return res.json({
        token: session.token,
        refreshToken: session.refreshToken,
        expiresInSeconds: session.expiresInSeconds,
        user: {
          userId: row.user_id,
          username: row.username,
          displayName: row.display_name,
          inviteCode: row.invite_code,
          createdAt: row.user_created_at,
        },
        device: {
          deviceId: row.device_id,
          name: row.device_name,
          type: row.device_type,
          isOnline: hub.isDeviceOnline(row.device_id),
          lastSeen: now,
          registeredAt: row.device_created_at,
          publicKeyFingerprint: row.public_key_fingerprint,
          isCurrentDevice: true,
          isRevoked: false,
        },
      });
    } catch (err) {
      next(err);
    }
  });

  router.post('/auth/refresh', async (req, res, next) => {
    try {
      const parsed = refreshSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid refresh token payload' });
      }
      const tokenHash = hashToken(parsed.data.refreshToken.trim());
      const rt = await db.get(
        `SELECT r.token_id, r.family_id, r.user_id, r.device_id, r.expires_at, r.revoked_at,
                d.revoked_at AS device_revoked_at
         FROM refresh_tokens r
         JOIN devices d ON d.device_id = r.device_id
         WHERE r.token_hash = $1`,
        [tokenHash],
      );
      if (!rt) {
        return res.status(401).json({ error: 'Invalid refresh token' });
      }
      if (rt.device_revoked_at !== null) {
        return res.status(401).json({ error: 'Device access has been revoked' });
      }
      if (rt.revoked_at !== null) {
        // Refresh token reuse detected -> revoke entire token family immediately
        const now = new Date().toISOString();
        await db.run(
          'UPDATE refresh_tokens SET revoked_at = $1 WHERE family_id = $2 AND revoked_at IS NULL',
          [now, rt.family_id],
        );
        return res.status(401).json({ error: 'Refresh token reuse detected; session family revoked' });
      }
      if (new Date(rt.expires_at).getTime() < Date.now()) {
        return res.status(401).json({ error: 'Refresh token expired' });
      }

      const now = new Date().toISOString();
      const rotated = await db.transaction(async (tx) => {
        const nextSession = await issueSessionTokens(tx, config, rt.user_id, rt.device_id, rt.family_id);
        const revokeOld = await tx.run(
          `UPDATE refresh_tokens SET revoked_at = $1, replaced_by_id = $2
           WHERE token_id = $3 AND revoked_at IS NULL`,
          [now, nextSession.refreshTokenId, rt.token_id],
        );
        if (revokeOld.changes !== 1) return null;
        return nextSession;
      });
      if (!rotated) {
        return res.status(401).json({ error: 'Refresh token already consumed' });
      }
      return res.json({
        token: rotated.token,
        refreshToken: rotated.refreshToken,
        expiresInSeconds: rotated.expiresInSeconds,
      });
    } catch (err) {
      next(err);
    }
  });

  router.post('/auth/logout', requireAuth, async (req, res, next) => {
    try {
      const now = new Date().toISOString();
      await db.transaction(async (tx) => {
        if (req.auth.jti && req.auth.tokenExp) {
          const expIso = new Date(req.auth.tokenExp * 1000).toISOString();
          await tx.run(
            `INSERT INTO revoked_tokens (jti, expires_at, revoked_at)
             VALUES ($1, $2, $3) ON CONFLICT (jti) DO NOTHING`,
            [req.auth.jti, expIso, now],
          );
        }
        await tx.run(
          'UPDATE refresh_tokens SET revoked_at = $1 WHERE device_id = $2 AND revoked_at IS NULL',
          [now, req.auth.deviceId],
        );
      });
      hub.disconnectDevice(req.auth.deviceId, 'Logged out');
      return res.json({ loggedOut: true });
    } catch (err) {
      next(err);
    }
  });

  router.get('/auth/me', requireAuth, async (req, res, next) => {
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
      const mapRow = (d, isOwner) => {
        const online = d.revoked_at === null && hub.isDeviceOnline(d.device_id);
        return {
          deviceId: d.device_id,
          name: d.device_name,
          type: d.device_type,
          isOnline: online,
          lastSeen: d.revoked_at ? 'Revoked' : online ? 'Online' : d.last_seen,
          registeredAt: d.created_at,
          publicKeyFingerprint: d.public_key_fingerprint,
          isCurrentDevice: d.device_id === req.auth.deviceId,
          isRevoked: d.revoked_at !== null,
          isOwner,
          isShared: !isOwner,
        };
      };
      return res.json({
        user: req.auth.user,
        devices: [
          ...ownedRows.map((d) => mapRow(d, true)),
          ...sharedRows.map((d) => mapRow(d, false)),
        ],
      });
    } catch (err) {
      next(err);
    }
  });

  router.patch('/auth/profile', requireAuth, async (req, res, next) => {
    try {
      const parsed = profilePatchSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid profile update', details: parsed.error.flatten() });
      }
      const nextDisplayName = parsed.data.displayName?.trim() || req.auth.user.displayName;
      let nextUsername = req.auth.user.username;

      if (parsed.data.username !== undefined) {
        nextUsername = normalizeUsername(parsed.data.username);
        if (!isValidUsername(nextUsername)) {
          return res.status(400).json({ error: 'Invalid username format' });
        }
        const clash = await db.get(
          'SELECT user_id FROM users WHERE username_lower = $1 AND user_id != $2',
          [nextUsername, req.auth.userId],
        );
        if (clash) {
          return res.status(409).json({ error: 'Username is already taken' });
        }
      }

      const now = new Date().toISOString();
      await db.run(
        `UPDATE users SET username = $1, username_lower = $2, display_name = $3, updated_at = $4
         WHERE user_id = $5`,
        [nextUsername, nextUsername, nextDisplayName, now, req.auth.userId],
      );

      hub.broadcastUserEvent(req.auth.userId, {
        type: 'profile:updated',
        userId: req.auth.userId,
        username: nextUsername,
        displayName: nextDisplayName,
      });

      return res.json({
        user: {
          ...req.auth.user,
          username: nextUsername,
          displayName: nextDisplayName,
        },
      });
    } catch (err) {
      next(err);
    }
  });

  router.post('/auth/invite-code/rotate', requireAuth, async (req, res, next) => {
    try {
      let nextCode = generateInviteCode();
      for (let i = 0; i < 5; i++) {
        const clash = await db.get('SELECT user_id FROM users WHERE invite_code = $1', [nextCode]);
        if (!clash) break;
        nextCode = generateInviteCode();
      }
      const now = new Date().toISOString();
      await db.run(
        'UPDATE users SET invite_code = $1, updated_at = $2 WHERE user_id = $3',
        [nextCode, now, req.auth.userId],
      );
      return res.json({ inviteCode: nextCode });
    } catch (err) {
      next(err);
    }
  });

  return router;
}
