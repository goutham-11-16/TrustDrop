import crypto from 'node:crypto';
import express from 'express';
import { z } from 'zod';
import {
  formatPublicKeyFingerprint,
  generateInviteCode,
  generateLinkCode,
  generateRandomUsername,
  generateRecoveryKey,
  hashToken,
  issueSessionTokens,
  isValidUsername,
  newId,
  normalizeLinkCode,
  normalizeRecoveryKey,
  normalizeUsername,
  verifyDeviceSignature,
} from '../security/crypto.js';
import {
  toBase64Url,
  verifyPasskeyAssertion,
  verifyPasskeyRegistration,
} from '../security/webauthn.js';
import { verifyGoogleOrFirebaseToken } from '../security/googleAuth.js';
import { isAllowedCorsOrigin } from '../config.js';
import {
  cancelScheduledDeletionOnLogin,
  executeUserDataDeletion,
} from './deletionHelper.js';

const refreshSchema = z.object({
  refreshToken: z.string().min(12).max(256),
});

const DEVICE_TYPES = ['PHONE', 'ANDROID_TV', 'DESKTOP', 'WEB'];

const registerSchema = z.object({
  username: z.string().min(3).max(30),
  displayName: z.string().min(1).max(60),
  deviceName: z.string().min(1).max(80).default('Android Phone'),
  deviceType: z.enum(DEVICE_TYPES).default('PHONE'),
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

const recoverSchema = z.object({
  usernameOrHandle: z.string().trim().min(3).max(80),
  recoveryKey: z.string().trim().min(16).max(200),
  deviceName: z.string().trim().max(120).nullish(),
  deviceType: z.enum(DEVICE_TYPES).default('PHONE'),
  publicKey: z.string().trim().min(16).max(4096),
});

const linkStartSchema = z.object({
  deviceName: z.string().trim().max(120).nullish(),
  deviceType: z.enum(DEVICE_TYPES).default('PHONE'),
  publicKey: z.string().trim().min(16).max(4096),
});

const linkApproveSchema = z.object({
  linkTokenOrCode: z.string().min(4).max(200),
});

const passkeyRegVerifySchema = z.object({
  challengeId: z.string().min(4),
  registrationJson: z.union([z.string().min(10), z.record(z.string(), z.any())]),
  label: z.string().min(1).max(80).optional(),
});

const passkeyLoginOptsSchema = z.object({
  usernameOrHandle: z.string().max(80).optional(),
});

const passkeyLoginVerifySchema = z.object({
  challengeId: z.string().min(4),
  assertionJson: z.union([z.string().min(10), z.record(z.string(), z.any())]),
  deviceName: z.string().trim().max(120).nullish(),
  deviceType: z.enum(DEVICE_TYPES).default('PHONE'),
  publicKey: z.string().trim().min(16).max(4096),
});

const deleteRequestSchema = z.object({
  scope: z.enum(['HISTORY_ONLY', 'FULL_ACCOUNT']).default('HISTORY_ONLY'),
  confirmUsername: z.string().max(80).optional(),
  reason: z.string().max(120).optional(),
  feedback: z.string().max(1000).optional(),
});

const googleAuthSchema = z.object({
  idToken: z.string().trim().min(8).max(12000),
  deviceName: z.string().trim().max(120).nullish(),
  deviceType: z.enum(DEVICE_TYPES).default('PHONE'),
  publicKey: z.string().trim().min(16).max(4096),
  preferredUsername: z.string().trim().max(60).nullish(),
  displayName: z.string().trim().max(200).nullish(),
});

const googleLinkSchema = z.object({
  idToken: z.string().trim().min(8).max(12000),
  mergeExisting: z.preprocess((v) => v ?? false, z.boolean()),
});

function defaultDeviceNameForType(deviceType) {
  switch (deviceType) {
    case 'ANDROID_TV':
      return 'Android TV';
    case 'DESKTOP':
      return 'Desktop';
    case 'WEB':
      return 'Web Browser';
    default:
      return 'Android Phone';
  }
}

function normalizeDeviceName(rawName, deviceType) {
  const cleaned = String(rawName || '').trim().slice(0, 80);
  return cleaned || defaultDeviceNameForType(deviceType);
}

export function createAuthRouter({ config, configOverrides = {}, db, requireAuth, hub, fcm = null }) {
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

      const recoveryKey = generateRecoveryKey();
      const recoveryHash = hashToken(normalizeRecoveryKey(recoveryKey));

      const session = await db.transaction(async (tx) => {
        await tx.run(
          `INSERT INTO users (user_id, username, username_lower, display_name, invite_code, recovery_key_hash, recovery_key_updated_at, created_at, updated_at)
           VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)`,
          [userId, username, username, displayName.trim(), inviteCode, recoveryHash, now, now, now],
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
        recoveryKey,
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
      const deletionCheck = await cancelScheduledDeletionOnLogin(db, row.user_id, hub, fcm);
      if (deletionCheck.expiredAndDeleted) {
        return res.status(401).json({ error: 'Account permanently deleted after 30-day grace period' });
      }

      const session = await issueSessionTokens(db, config, row.user_id, row.device_id);
      return res.json({
        token: session.token,
        refreshToken: session.refreshToken,
        expiresInSeconds: session.expiresInSeconds,
        deletionCancelledOnLogin: deletionCheck.deletionCancelledOnLogin,
        previousDeletionScheduledFor: deletionCheck.previousDeletionScheduledFor,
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
        await tx.run(
          'UPDATE devices SET fcm_token = NULL, fcm_updated_at = NULL WHERE device_id = $1',
          [req.auth.deviceId],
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

  function resolveRpId(req) {
    const explicit = String(config.webauthnRpId || process.env.WEBAUTHN_RP_ID || '').trim();
    if (explicit) return explicit;
    const originHeader = String(req.headers.origin || '').trim();
    if (originHeader) {
      try {
        const originUrl = new URL(originHeader);
        const isAllowedCors =
          isAllowedCorsOrigin(originHeader, config) ||
          (config.nodeEnv !== 'production' && (originUrl.hostname === 'localhost' || originUrl.hostname === '127.0.0.1'));
        if (isAllowedCors && originUrl.hostname) {
          return originUrl.hostname;
        }
      } catch {
        // fall through
      }
    }
    const rawHost = String(req.headers['x-forwarded-host'] || req.headers.host || 'trustdrop.app')
      .split(',')[0]
      .trim();
    return rawHost.replace(/:\d+$/, '') || 'trustdrop.app';
  }

  async function enrollRecoveredDevice({ userId, deviceName, deviceType, publicKey, methodLabel }) {
    const deletionCheck = await cancelScheduledDeletionOnLogin(db, userId, hub, fcm);
    if (deletionCheck.expiredAndDeleted) {
      const err = new Error('Account permanently deleted after 30-day grace period');
      err.statusCode = 401;
      throw err;
    }

    const now = new Date().toISOString();
    const deviceId = newId('dev');
    const cleanDeviceName = normalizeDeviceName(deviceName, deviceType);
    const cleanPublicKey = String(publicKey || '').trim();
    const fingerprint = formatPublicKeyFingerprint(cleanPublicKey);

    const { session, user } = await db.transaction(async (tx) => {
      const userRow = await tx.get(
        'SELECT user_id, username, display_name, invite_code, created_at FROM users WHERE user_id = $1',
        [userId],
      );
      if (!userRow) throw new Error('Account not found');
      await tx.run(
        `INSERT INTO devices (device_id, user_id, device_name, device_type, public_key, public_key_fingerprint, last_seen, created_at)
         VALUES ($1, $2, $3, $4, $5, $6, $7, $8)`,
        [deviceId, userId, cleanDeviceName, deviceType, cleanPublicKey, fingerprint, now, now],
      );
      await tx.run(
        `INSERT INTO notifications (notification_id, user_id, kind, title, body, unread, created_at)
         VALUES ($1, $2, 'DEVICE_ALERT', $3, $4, 1, $5)`,
        [
          newId('notif'),
          userId,
          `Account restored on ${cleanDeviceName}`,
          `Recovered via ${methodLabel}. Revoke unused old devices in Manage Devices anytime.`,
          now,
        ],
      );
      const tok = await issueSessionTokens(tx, config, userId, deviceId);
      return { session: tok, user: userRow };
    });

    return {
      token: session.token,
      refreshToken: session.refreshToken,
      expiresInSeconds: session.expiresInSeconds,
      deletionCancelledOnLogin: deletionCheck.deletionCancelledOnLogin,
      previousDeletionScheduledFor: deletionCheck.previousDeletionScheduledFor,
      user: {
        userId: user.user_id,
        username: user.username,
        displayName: user.display_name,
        inviteCode: user.invite_code,
        createdAt: user.created_at,
      },
      device: {
        deviceId,
        name: cleanDeviceName,
        type: deviceType,
        isOnline: false,
        lastSeen: now,
        registeredAt: now,
        publicKeyFingerprint: fingerprint,
        isCurrentDevice: true,
        isRevoked: false,
      },
    };
  }

  // --- Recovery Key / QR ---

  router.get('/auth/recovery-status', requireAuth, async (req, res, next) => {
    try {
      const [userRow, pkCountRow] = await Promise.all([
        db.get(
          'SELECT recovery_key_hash, recovery_key_updated_at, google_email FROM users WHERE user_id = $1',
          [req.auth.userId],
        ),
        db.get('SELECT COUNT(*) AS cnt FROM passkey_credentials WHERE user_id = $1', [req.auth.userId]),
      ]);
      return res.json({
        hasRecoveryKey: Boolean(userRow?.recovery_key_hash),
        recoveryKeyUpdatedAt: userRow?.recovery_key_updated_at || null,
        passkeyCount: Number(pkCountRow?.cnt || 0),
        googleEmail: userRow?.google_email || null,
      });
    } catch (err) {
      next(err);
    }
  });

  router.post('/auth/recovery-key/rotate', requireAuth, async (req, res, next) => {
    try {
      const recoveryKey = generateRecoveryKey();
      const normalized = normalizeRecoveryKey(recoveryKey);
      const recoveryHash = hashToken(normalized);
      const now = new Date().toISOString();
      await db.run(
        'UPDATE users SET recovery_key_hash = $1, recovery_key_updated_at = $2, updated_at = $2 WHERE user_id = $3',
        [recoveryHash, now, req.auth.userId],
      );
      return res.json({
        recoveryKey,
        updatedAt: now,
        qrPayload: `trustdrop://recover?username=${encodeURIComponent(req.auth.user.username)}&key=${encodeURIComponent(recoveryKey)}`,
      });
    } catch (err) {
      next(err);
    }
  });

  router.post('/auth/recover', async (req, res, next) => {
    try {
      const parsed = recoverSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid recovery request', details: parsed.error.flatten() });
      }
      const normKey = normalizeRecoveryKey(parsed.data.recoveryKey);
      if (!normKey) {
        return res.status(400).json({ error: 'Invalid recovery key format (expected TD-REC-...)' });
      }
      const suppliedHash = Buffer.from(hashToken(normKey), 'hex');
      const rawHandle = parsed.data.usernameOrHandle.trim();
      const normUser = normalizeUsername(rawHandle);
      const user = await db.get(
        `SELECT user_id, recovery_key_hash
         FROM users WHERE username_lower = $1 OR invite_code = $2 OR user_id = $3`,
        [normUser, rawHandle.toUpperCase(), rawHandle],
      );
      if (!user || !user.recovery_key_hash) {
        return res.status(401).json({ error: 'Invalid @username or recovery key' });
      }
      const storedHash = Buffer.from(user.recovery_key_hash, 'hex');
      if (storedHash.length !== suppliedHash.length || !crypto.timingSafeEqual(storedHash, suppliedHash)) {
        return res.status(401).json({ error: 'Invalid @username or recovery key' });
      }

      try {
        const payload = await enrollRecoveredDevice({
          userId: user.user_id,
          deviceName: parsed.data.deviceName,
          deviceType: parsed.data.deviceType,
          publicKey: parsed.data.publicKey,
          methodLabel: 'Recovery Key',
        });
        return res.status(200).json(payload);
      } catch (err) {
        if (err?.statusCode === 401) {
          return res.status(401).json({ error: err.message });
        }
        throw err;
      }
    } catch (err) {
      next(err);
    }
  });

  // --- Approve from Another Signed-In Device (QR / 6-digit code) ---

  router.post(['/auth/link/start', '/auth/device-link/start'], async (req, res, next) => {
    try {
      const parsed = linkStartSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid device link request' });
      }
      const linkId = newId('lnk');
      const linkToken = `tdlink_${crypto.randomBytes(24).toString('base64url')}`;
      let linkCode = generateLinkCode();
      for (let i = 0; i < 6; i++) {
        const clash = await db.get('SELECT link_id FROM device_link_sessions WHERE link_code = $1', [linkCode]);
        if (!clash) break;
        linkCode = generateLinkCode();
      }
      const now = new Date().toISOString();
      const expiresAt = new Date(Date.now() + 5 * 60 * 1000).toISOString();
      const cleanDeviceName = normalizeDeviceName(parsed.data.deviceName, parsed.data.deviceType);
      const cleanPublicKey = parsed.data.publicKey.trim();
      const fingerprint = formatPublicKeyFingerprint(cleanPublicKey);

      await db.run(
        `INSERT INTO device_link_sessions
           (link_id, link_token, link_code, device_name, device_type, public_key, public_key_fingerprint, expires_at, created_at)
         VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9)`,
        [
          linkId,
          linkToken,
          linkCode,
          cleanDeviceName,
          parsed.data.deviceType,
          cleanPublicKey,
          fingerprint,
          expiresAt,
          now,
        ],
      );

      return res.status(201).json({
        linkId,
        linkToken,
        linkCode,
        expiresAt,
        qrPayload: `trustdrop://link/${linkToken}`,
      });
    } catch (err) {
      next(err);
    }
  });

  router.get(['/auth/link/:linkId', '/auth/device-link/:linkId'], async (req, res, next) => {
    try {
      const providedToken = String(req.query.linkToken || '').trim();
      const session = await db.get(
        `SELECT link_id, link_token, device_name, device_type, approved_by_user_id, approved_device_id, delivered_at, expires_at
         FROM device_link_sessions WHERE link_id = $1`,
        [req.params.linkId],
      );
      if (!session) {
        return res.status(404).json({ error: 'Device link session not found' });
      }
      if (!providedToken || session.link_token !== providedToken) {
        return res.status(403).json({ error: 'Invalid link session token' });
      }
      if (new Date(session.expires_at).getTime() < Date.now()) {
        return res.status(410).json({ error: 'Device link code expired' });
      }
      if (!session.approved_by_user_id || !session.approved_device_id) {
        return res.json({ status: 'PENDING', expiresAt: session.expires_at });
      }
      if (session.delivered_at !== null) {
        return res.status(410).json({ error: 'Device link credentials already consumed' });
      }

      const now = new Date().toISOString();
      const delivery = await db.transaction(async (tx) => {
        const claimed = await tx.run(
          `UPDATE device_link_sessions SET delivered_at = $1
           WHERE link_id = $2 AND approved_by_user_id IS NOT NULL AND delivered_at IS NULL AND expires_at >= $3`,
          [now, session.link_id, now],
        );
        if (claimed.changes !== 1) return null;
        const userRow = await tx.get(
          'SELECT user_id, username, display_name, invite_code, created_at FROM users WHERE user_id = $1',
          [session.approved_by_user_id],
        );
        const devRow = await tx.get(
          `SELECT device_id, device_name, device_type, public_key_fingerprint, created_at
           FROM devices WHERE device_id = $1`,
          [session.approved_device_id],
        );
        if (!userRow || !devRow) return null;
        const tok = await issueSessionTokens(tx, config, userRow.user_id, devRow.device_id);
        return { tok, userRow, devRow };
      });
      if (!delivery) {
        return res.status(410).json({ error: 'Device link session expired or already consumed' });
      }

      const deletionCheck = await cancelScheduledDeletionOnLogin(db, delivery.userRow.user_id, hub, fcm);
      if (deletionCheck.expiredAndDeleted) {
        return res.status(401).json({ error: 'Account permanently deleted after 30-day grace period' });
      }

      return res.json({
        status: 'APPROVED',
        token: delivery.tok.token,
        refreshToken: delivery.tok.refreshToken,
        expiresInSeconds: delivery.tok.expiresInSeconds,
        deletionCancelledOnLogin: deletionCheck.deletionCancelledOnLogin,
        previousDeletionScheduledFor: deletionCheck.previousDeletionScheduledFor,
        user: {
          userId: delivery.userRow.user_id,
          username: delivery.userRow.username,
          displayName: delivery.userRow.display_name,
          inviteCode: delivery.userRow.invite_code,
          createdAt: delivery.userRow.created_at,
        },
        device: {
          deviceId: delivery.devRow.device_id,
          name: delivery.devRow.device_name,
          type: delivery.devRow.device_type,
          isOnline: false,
          lastSeen: now,
          registeredAt: delivery.devRow.created_at,
          publicKeyFingerprint: delivery.devRow.public_key_fingerprint,
          isCurrentDevice: true,
          isRevoked: false,
        },
      });
    } catch (err) {
      next(err);
    }
  });

  router.post(['/auth/link/approve', '/auth/device-link/approve'], requireAuth, async (req, res, next) => {
    try {
      const parsed = linkApproveSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Provide a valid 6-digit link code or QR payload' });
      }
      let raw = parsed.data.linkTokenOrCode.trim();
      if (raw.startsWith('trustdrop://link/')) {
        raw = raw.slice('trustdrop://link/'.length).split('?')[0].trim();
      } else if (raw.startsWith('trustdrop://device-link/')) {
        raw = raw.slice('trustdrop://device-link/'.length).split('?')[0].trim();
      }
      const digits = normalizeLinkCode(raw);

      const session = await db.get(
        `SELECT link_id, device_name, device_type, public_key, public_key_fingerprint, approved_by_user_id, expires_at
         FROM device_link_sessions
         WHERE link_token = $1 OR (LENGTH($2) = 6 AND link_code = $2)`,
        [raw, digits],
      );
      if (!session) {
        return res.status(404).json({ error: 'Device link session not found' });
      }
      if (new Date(session.expires_at).getTime() < Date.now()) {
        return res.status(410).json({ error: 'Device link code expired' });
      }
      if (session.approved_by_user_id) {
        return res.status(409).json({ error: 'Device link code already approved' });
      }

      const now = new Date().toISOString();
      const newDeviceId = newId('dev');
      const ok = await db.transaction(async (tx) => {
        const updated = await tx.run(
          `UPDATE device_link_sessions SET approved_by_user_id = $1, approved_device_id = $2, approved_at = $3
           WHERE link_id = $4 AND approved_by_user_id IS NULL AND expires_at >= $5`,
          [req.auth.userId, newDeviceId, now, session.link_id, now],
        );
        if (updated.changes !== 1) return false;
        await tx.run(
          `INSERT INTO devices (device_id, user_id, device_name, device_type, public_key, public_key_fingerprint, last_seen, created_at)
           VALUES ($1, $2, $3, $4, $5, $6, $7, $8)`,
          [
            newDeviceId,
            req.auth.userId,
            session.device_name,
            session.device_type,
            session.public_key,
            session.public_key_fingerprint,
            now,
            now,
          ],
        );
        await tx.run(
          `INSERT INTO notifications (notification_id, user_id, kind, title, body, unread, created_at)
           VALUES ($1, $2, 'DEVICE_ALERT', $3, $4, 1, $5)`,
          [
            newId('notif'),
            req.auth.userId,
            `Linked device approved: ${session.device_name}`,
            `Approved from ${req.auth.device?.device_name || 'your trusted device'}.`,
            now,
          ],
        );
        return true;
      });
      if (!ok) {
        return res.status(409).json({ error: 'Device link session expired or already approved' });
      }

      hub.broadcastUserEvent(req.auth.userId, {
        type: 'profile:updated',
        userId: req.auth.userId,
      });

      return res.json({
        approved: true,
        device: {
          deviceId: newDeviceId,
          name: session.device_name,
          type: session.device_type,
          isOnline: false,
          lastSeen: 'Linked',
          registeredAt: now,
          publicKeyFingerprint: session.public_key_fingerprint,
          isCurrentDevice: false,
          isRevoked: false,
        },
      });
    } catch (err) {
      next(err);
    }
  });

  // --- Android Passkey / Credential Manager (WebAuthn) ---

  router.post('/auth/passkey/register/options', requireAuth, async (req, res, next) => {
    try {
      const rpId = resolveRpId(req);
      const challenge = toBase64Url(crypto.randomBytes(32));
      const challengeId = newId('pkreg');
      const now = new Date().toISOString();
      const expiresAt = new Date(Date.now() + 5 * 60 * 1000).toISOString();

      await db.run(
        `INSERT INTO passkey_challenges (challenge_id, user_id, flow, challenge, rp_id, expires_at, created_at)
         VALUES ($1, $2, 'REGISTER', $3, $4, $5, $6)`,
        [challengeId, req.auth.userId, challenge, rpId, expiresAt, now],
      );

      const existingCreds = await db.all(
        'SELECT credential_id FROM passkey_credentials WHERE user_id = $1',
        [req.auth.userId],
      );

      const options = {
        challenge,
        rp: { name: 'TrustDrop', id: rpId },
        user: {
          id: toBase64Url(Buffer.from(req.auth.userId, 'utf8')),
          name: req.auth.user.username,
          displayName: req.auth.user.displayName,
        },
        pubKeyCredParams: [
          { type: 'public-key', alg: -7 },
          { type: 'public-key', alg: -257 },
        ],
        timeout: 120000,
        attestation: 'none',
        excludeCredentials: existingCreds.map((c) => ({
          type: 'public-key',
          id: c.credential_id,
        })),
        authenticatorSelection: {
          residentKey: 'required',
          requireResidentKey: true,
          userVerification: 'required',
        },
      };

      return res.json({
        challengeId,
        options,
        optionsJson: options,
      });
    } catch (err) {
      next(err);
    }
  });

  router.post('/auth/passkey/register/verify', requireAuth, async (req, res, next) => {
    try {
      const parsed = passkeyRegVerifySchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid passkey registration payload' });
      }
      const now = new Date().toISOString();
      const chal = await db.get(
        `SELECT challenge_id, user_id, flow, challenge, rp_id, expires_at, used_at
         FROM passkey_challenges WHERE challenge_id = $1 AND user_id = $2 AND flow = 'REGISTER'`,
        [parsed.data.challengeId, req.auth.userId],
      );
      if (!chal || chal.used_at !== null || new Date(chal.expires_at).getTime() < Date.now()) {
        return res.status(400).json({ error: 'Passkey registration challenge expired or invalid' });
      }

      const verified = verifyPasskeyRegistration({
        registrationJson: parsed.data.registrationJson,
        expectedChallenge: chal.challenge,
        expectedRpId: chal.rp_id,
      });

      const consumed = await db.transaction(async (tx) => {
        const resUse = await tx.run(
          `UPDATE passkey_challenges SET used_at = $1 WHERE challenge_id = $2 AND used_at IS NULL`,
          [now, chal.challenge_id],
        );
        if (resUse.changes !== 1) return false;
        await tx.run(
          `INSERT INTO passkey_credentials (credential_id, user_id, public_key_spki, alg, sign_count, label, created_at)
           VALUES ($1, $2, $3, $4, $5, $6, $7)
           ON CONFLICT (credential_id) DO UPDATE SET public_key_spki = EXCLUDED.public_key_spki, alg = EXCLUDED.alg`,
          [
            verified.credentialId,
            req.auth.userId,
            verified.publicKeySpki,
            verified.alg,
            verified.signCount,
            (parsed.data.label || 'Android Passkey').trim(),
            now,
          ],
        );
        return true;
      });
      if (!consumed) {
        return res.status(409).json({ error: 'Passkey registration challenge already consumed' });
      }

      const cntRow = await db.get(
        'SELECT COUNT(*) AS cnt FROM passkey_credentials WHERE user_id = $1',
        [req.auth.userId],
      );

      return res.status(201).json({
        registered: true,
        credentialId: verified.credentialId,
        passkeyCount: Number(cntRow?.cnt || 0),
      });
    } catch (err) {
      if (
        err?.statusCode === 400 ||
        (err?.message && /passkey|cbor|cose|clientData|authenticatorData|rp id/i.test(err.message))
      ) {
        return res.status(400).json({ error: err.message });
      }
      next(err);
    }
  });

  router.post('/auth/passkey/login/options', async (req, res, next) => {
    try {
      const parsed = passkeyLoginOptsSchema.safeParse(req.body || {});
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid passkey login options request' });
      }
      const rpId = resolveRpId(req);
      const challenge = toBase64Url(crypto.randomBytes(32));
      const challengeId = newId('pkauth');
      const now = new Date().toISOString();
      const expiresAt = new Date(Date.now() + 5 * 60 * 1000).toISOString();

      let allowCredentials = [];
      let userId = null;
      const rawHandle = String(parsed.data.usernameOrHandle || '').trim();
      if (rawHandle) {
        const normUser = normalizeUsername(rawHandle);
        const u = await db.get('SELECT user_id FROM users WHERE username_lower = $1', [normUser]);
        if (u) {
          userId = u.user_id;
          const creds = await db.all('SELECT credential_id FROM passkey_credentials WHERE user_id = $1', [u.user_id]);
          allowCredentials = creds.map((c) => ({ type: 'public-key', id: c.credential_id }));
        }
      }

      await db.run(
        `INSERT INTO passkey_challenges (challenge_id, user_id, flow, challenge, rp_id, expires_at, created_at)
         VALUES ($1, $2, 'LOGIN', $3, $4, $5, $6)`,
        [challengeId, userId, challenge, rpId, expiresAt, now],
      );

      const options = {
        challenge,
        rpId,
        timeout: 120000,
        userVerification: 'required',
        ...(allowCredentials.length > 0 ? { allowCredentials } : {}),
      };

      return res.json({
        challengeId,
        options,
        optionsJson: options,
      });
    } catch (err) {
      next(err);
    }
  });

  router.post('/auth/passkey/login/verify', async (req, res, next) => {
    try {
      const parsed = passkeyLoginVerifySchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid passkey assertion payload' });
      }
      let assertionObj;
      try {
        assertionObj =
          typeof parsed.data.assertionJson === 'string'
            ? JSON.parse(parsed.data.assertionJson)
            : parsed.data.assertionJson;
      } catch {
        return res.status(400).json({ error: 'Invalid passkey assertion JSON' });
      }
      const credId = String(assertionObj?.id || '').trim();
      if (!credId) {
        return res.status(400).json({ error: 'Missing passkey credential id' });
      }

      const now = new Date().toISOString();
      const chal = await db.get(
        `SELECT challenge_id, user_id, flow, challenge, rp_id, expires_at, used_at
         FROM passkey_challenges WHERE challenge_id = $1 AND flow = 'LOGIN'`,
        [parsed.data.challengeId],
      );
      if (!chal || chal.used_at !== null || new Date(chal.expires_at).getTime() < Date.now()) {
        return res.status(401).json({ error: 'Passkey challenge expired or invalid' });
      }

      const cred = await db.get(
        'SELECT credential_id, user_id, public_key_spki, sign_count FROM passkey_credentials WHERE credential_id = $1',
        [credId],
      );
      if (!cred || (chal.user_id && chal.user_id !== cred.user_id)) {
        return res.status(401).json({ error: 'Passkey not recognized for this account' });
      }

      const verified = verifyPasskeyAssertion({
        assertionJson: assertionObj,
        expectedChallenge: chal.challenge,
        expectedRpId: chal.rp_id,
        publicKeySpki: cred.public_key_spki,
      });

      const consumed = await db.run(
        'UPDATE passkey_challenges SET used_at = $1 WHERE challenge_id = $2 AND used_at IS NULL',
        [now, chal.challenge_id],
      );
      if (consumed.changes !== 1) {
        return res.status(401).json({ error: 'Passkey challenge already consumed' });
      }

      await db.run('UPDATE passkey_credentials SET sign_count = $1 WHERE credential_id = $2', [
        verified.signCount,
        cred.credential_id,
      ]);

      const payload = await enrollRecoveredDevice({
        userId: cred.user_id,
        deviceName: parsed.data.deviceName,
        deviceType: parsed.data.deviceType,
        publicKey: parsed.data.publicKey,
        methodLabel: 'Passkey',
      });
      return res.json(payload);
    } catch (err) {
      if (err?.statusCode === 400) {
        return res.status(400).json({ error: err.message });
      }
      if (
        err?.statusCode === 401 ||
        (err?.message && /passkey|signature|clientData|authenticatorData|rp id/i.test(err.message))
      ) {
        return res.status(401).json({ error: err.message });
      }
      next(err);
    }
  });

  // --- Sign in with Google / Firebase Auth (Phone multi-device & uninstall recovery) ---

  router.post('/auth/google', async (req, res, next) => {
    try {
      const parsed = googleAuthSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid Google sign-in payload' });
      }
      let identity;
      try {
        identity = await verifyGoogleOrFirebaseToken(parsed.data.idToken, configOverrides);
      } catch (err) {
        return res.status(401).json({ error: err?.message || 'Google authentication failed' });
      }
      const cleanEmail = String(identity.email || '').trim().toLowerCase();
      identity = { ...identity, email: cleanEmail };

      const existing = await db.get(
        `SELECT user_id, google_sub, firebase_uid, google_email
         FROM users
         WHERE google_sub = $1
            OR (CAST($2 AS TEXT) IS NOT NULL AND firebase_uid = CAST($2 AS TEXT))
            OR LOWER(google_email) = $3`,
        [identity.googleSub, identity.firebaseUid, identity.email.toLowerCase()],
      );

      const normalizedDeviceName = normalizeDeviceName(parsed.data.deviceName, parsed.data.deviceType);

      if (existing) {
        const now = new Date().toISOString();
        await db.run(
          `UPDATE users
           SET google_sub = COALESCE(google_sub, CAST($1 AS TEXT)),
               firebase_uid = COALESCE(firebase_uid, CAST($2 AS TEXT)),
               google_email = $3,
               updated_at = $4
           WHERE user_id = $5`,
          [identity.googleSub, identity.firebaseUid, identity.email, now, existing.user_id],
        );
        try {
          const payload = await enrollRecoveredDevice({
            userId: existing.user_id,
            deviceName: normalizedDeviceName,
            deviceType: parsed.data.deviceType,
            publicKey: parsed.data.publicKey,
            methodLabel: `Google (${identity.email})`,
          });
          return res.status(200).json({
            ...payload,
            googleEmail: identity.email,
            isNewAccount: false,
          });
        } catch (err) {
          if (err?.statusCode === 401) {
            return res.status(401).json({ error: err.message });
          }
          throw err;
        }
      }

      // First sign-in with this Gmail -> create a unified TrustDrop account
      const emailStem = identity.email
        .split('@')[0]
        .toLowerCase()
        .replace(/[^a-z0-9_.]/g, '')
        .slice(0, 15);
      let chosenUsername = parsed.data.preferredUsername
        ? normalizeUsername(parsed.data.preferredUsername)
        : '';
      if (!isValidUsername(chosenUsername)) {
        const base = emailStem.length >= 3 ? emailStem : 'trustdrop';
        chosenUsername = `@${base}_${crypto.randomInt(1000, 9999)}`;
      }
      for (let i = 0; i < 6; i++) {
        const taken = await db.get('SELECT user_id FROM users WHERE username_lower = $1', [chosenUsername]);
        if (!taken && isValidUsername(chosenUsername)) break;
        chosenUsername = generateRandomUsername();
      }

      const displayName = (
        [parsed.data.displayName, identity.name, identity.email.split('@')[0], 'TrustDrop User']
          .map((s) => String(s || '').trim())
          .find(Boolean) || 'TrustDrop User'
      ).slice(0, 60);
      const now = new Date().toISOString();
      const userId = newId('td_usr');
      const deviceId = newId('dev');
      const fingerprint = formatPublicKeyFingerprint(parsed.data.publicKey);
      let inviteCode = generateInviteCode();
      for (let i = 0; i < 5; i++) {
        const clash = await db.get('SELECT user_id FROM users WHERE invite_code = $1', [inviteCode]);
        if (!clash) break;
        inviteCode = generateInviteCode();
      }
      const recoveryKey = generateRecoveryKey();
      const recoveryHash = hashToken(normalizeRecoveryKey(recoveryKey));

      const session = await db.transaction(async (tx) => {
        await tx.run(
          `INSERT INTO users
             (user_id, username, username_lower, display_name, invite_code, recovery_key_hash, recovery_key_updated_at, google_sub, google_email, firebase_uid, created_at, updated_at)
           VALUES ($1, $2, $3, $4, $5, $6, $7, $8, $9, $10, $11, $12)`,
          [
            userId,
            chosenUsername,
            chosenUsername,
            displayName,
            inviteCode,
            recoveryHash,
            now,
            identity.googleSub,
            identity.email,
            identity.firebaseUid,
            now,
            now,
          ],
        );
        await tx.run(
          `INSERT INTO devices (device_id, user_id, device_name, device_type, public_key, public_key_fingerprint, last_seen, created_at)
           VALUES ($1, $2, $3, $4, $5, $6, $7, $8)`,
          [deviceId, userId, normalizedDeviceName, parsed.data.deviceType, parsed.data.publicKey.trim(), fingerprint, now, now],
        );
        await tx.run(
          `INSERT INTO notifications (notification_id, user_id, kind, title, body, unread, created_at)
           VALUES ($1, $2, 'DEVICE_ALERT', $3, $4, 1, $5)`,
          [
            newId('notif'),
            userId,
            'Signed in with Google',
            `Devices signing in with ${identity.email} automatically share this TrustDrop account.`,
            now,
          ],
        );
        return issueSessionTokens(tx, config, userId, deviceId);
      });

      return res.status(201).json({
        token: session.token,
        refreshToken: session.refreshToken,
        expiresInSeconds: session.expiresInSeconds,
        recoveryKey,
        googleEmail: identity.email,
        isNewAccount: true,
        deletionCancelledOnLogin: false,
        user: {
          userId,
          username: chosenUsername,
          displayName,
          inviteCode,
          createdAt: now,
        },
        device: {
          deviceId,
          name: normalizedDeviceName,
          type: parsed.data.deviceType,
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

  router.post('/auth/google/link', requireAuth, async (req, res, next) => {
    try {
      const parsed = googleLinkSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid Google link payload' });
      }
      let identity;
      try {
        identity = await verifyGoogleOrFirebaseToken(parsed.data.idToken, configOverrides);
      } catch (err) {
        return res.status(401).json({ error: err?.message || 'Google verification failed' });
      }
      identity = { ...identity, email: String(identity.email || '').trim().toLowerCase() };

      const currentUser = await db.get('SELECT * FROM users WHERE user_id = $1', [req.auth.userId]);
      const ownerClash = await db.get(
        `SELECT * FROM users
         WHERE (google_sub = $1 OR (CAST($2 AS TEXT) IS NOT NULL AND firebase_uid = CAST($2 AS TEXT)) OR LOWER(google_email) = $3)
           AND user_id != $4`,
        [identity.googleSub, identity.firebaseUid, identity.email.toLowerCase(), req.auth.userId],
      );
      if (ownerClash) {
        if (!parsed.data.mergeExisting) {
          return res.status(409).json({
            error: `${identity.email} is already linked to another TrustDrop account (${ownerClash.username})`,
            canMergeExisting: true,
            existingUsername: ownerClash.username,
          });
        }
        if (currentUser?.google_sub && currentUser.google_sub !== identity.googleSub) {
          return res.status(409).json({
            error: `This profile is already linked to ${currentUser.google_email || 'another Google account'}`,
          });
        }

        const sourceUserId = req.auth.userId;
        const targetUserId = ownerClash.user_id;
        const now = new Date().toISOString();
        const wasScheduledForDeletion = Boolean(ownerClash.deletion_scheduled_for);
        const prevScheduledFor = ownerClash.deletion_scheduled_for || null;
        const movedDevices = await db.all('SELECT device_id FROM devices WHERE user_id = $1', [sourceUserId]);

        const session = await db.transaction(async (tx) => {
          // 1. Move all devices (including current phone & paired TVs) to target Google account
          await tx.run('UPDATE devices SET user_id = $1 WHERE user_id = $2', [targetUserId, sourceUserId]);

          // 2. Merge contacts without violating UNIQUE(owner_user_id, contact_user_id) or self-loops
          await tx.run(
            `DELETE FROM contacts
             WHERE (owner_user_id = $1 AND contact_user_id = $2)
                OR (owner_user_id = $2 AND contact_user_id = $1)`,
            [targetUserId, sourceUserId],
          );
          await tx.run(
            `DELETE FROM contacts
             WHERE owner_user_id = $1
               AND contact_user_id IN (SELECT contact_user_id FROM contacts WHERE owner_user_id = $2)`,
            [sourceUserId, targetUserId],
          );
          await tx.run('UPDATE contacts SET owner_user_id = $1 WHERE owner_user_id = $2', [targetUserId, sourceUserId]);
          await tx.run(
            `DELETE FROM contacts
             WHERE contact_user_id = $1
               AND owner_user_id IN (SELECT owner_user_id FROM contacts WHERE contact_user_id = $2)`,
            [sourceUserId, targetUserId],
          );
          await tx.run('UPDATE contacts SET contact_user_id = $1 WHERE contact_user_id = $2', [targetUserId, sourceUserId]);

          // 3. Merge groups & memberships cleanly
          await tx.run('UPDATE groups SET owner_user_id = $1 WHERE owner_user_id = $2', [targetUserId, sourceUserId]);
          await tx.run(
            `DELETE FROM group_members
             WHERE user_id = $1
               AND group_id IN (SELECT group_id FROM group_members WHERE user_id = $2)`,
            [sourceUserId, targetUserId],
          );
          await tx.run('UPDATE group_members SET user_id = $1 WHERE user_id = $2', [targetUserId, sourceUserId]);

          // 4. Merge shared device access, transfer history, notifications, passkeys & link sessions
          await tx.run('UPDATE shared_device_access SET granted_by_user_id = $1 WHERE granted_by_user_id = $2', [targetUserId, sourceUserId]);
          await tx.run(
            `DELETE FROM shared_device_access
             WHERE user_id = $1
               AND device_id IN (SELECT device_id FROM shared_device_access WHERE user_id = $2)`,
            [sourceUserId, targetUserId],
          );
          await tx.run('UPDATE shared_device_access SET user_id = $1 WHERE user_id = $2', [targetUserId, sourceUserId]);

          await tx.run('UPDATE transfer_history SET sender_user_id = $1 WHERE sender_user_id = $2', [targetUserId, sourceUserId]);
          await tx.run('UPDATE transfer_history SET receiver_user_id = $1 WHERE receiver_user_id = $2', [targetUserId, sourceUserId]);
          await tx.run('UPDATE notifications SET user_id = $1 WHERE user_id = $2', [targetUserId, sourceUserId]);
          await tx.run('UPDATE passkey_credentials SET user_id = $1 WHERE user_id = $2', [targetUserId, sourceUserId]);
          await tx.run('UPDATE passkey_challenges SET user_id = $1 WHERE user_id = $2', [targetUserId, sourceUserId]);
          await tx.run('UPDATE quick_drop_sessions SET receiver_user_id = $1 WHERE receiver_user_id = $2', [targetUserId, sourceUserId]);
          await tx.run('UPDATE tv_pair_sessions SET claimed_by_user_id = $1 WHERE claimed_by_user_id = $2', [targetUserId, sourceUserId]);
          await tx.run('UPDATE device_link_sessions SET approved_by_user_id = $1 WHERE approved_by_user_id = $2', [targetUserId, sourceUserId]);
          await tx.run('UPDATE pending_transfer_offers SET sender_user_id = $1 WHERE sender_user_id = $2', [targetUserId, sourceUserId]);
          await tx.run('UPDATE pending_transfer_offers SET target_user_id = $1 WHERE target_user_id = $2', [targetUserId, sourceUserId]);
          await tx.run('UPDATE ws_online_devices SET user_id = $1 WHERE user_id = $2', [targetUserId, sourceUserId]);
          await tx.run('UPDATE auth_challenges SET user_id = $1 WHERE user_id = $2', [targetUserId, sourceUserId]);
          await tx.run('UPDATE refresh_tokens SET user_id = $1 WHERE user_id = $2', [targetUserId, sourceUserId]);

          // 5. Clear any Google unique columns on source row before updating target row, preserve recovery key & cancel 30-day deletion
          await tx.run('UPDATE users SET google_sub = NULL, firebase_uid = NULL WHERE user_id = $1', [sourceUserId]);
          await tx.run(
            `UPDATE users
             SET google_sub = $1,
                 firebase_uid = COALESCE(CAST($2 AS TEXT), firebase_uid),
                 google_email = $3,
                 recovery_key_hash = COALESCE(recovery_key_hash, CAST($4 AS TEXT)),
                 recovery_key_updated_at = COALESCE(recovery_key_updated_at, CAST($5 AS TEXT)),
                 deletion_requested_at = NULL,
                 deletion_scheduled_for = NULL,
                 updated_at = $6
             WHERE user_id = $7`,
            [
              identity.googleSub,
              identity.firebaseUid,
              identity.email,
              currentUser?.recovery_key_hash || null,
              currentUser?.recovery_key_updated_at || null,
              now,
              targetUserId,
            ],
          );

          // 6. Remove now-empty temporary skipped-login user row
          await tx.run('DELETE FROM users WHERE user_id = $1', [sourceUserId]);
          await tx.run('UPDATE devices SET last_seen = $1 WHERE device_id = $2', [now, req.auth.deviceId]);

          return issueSessionTokens(tx, config, targetUserId, req.auth.deviceId);
        });

        const targetUser = await db.get('SELECT * FROM users WHERE user_id = $1', [targetUserId]);
        const currentDevice = await db.get('SELECT * FROM devices WHERE device_id = $1', [req.auth.deviceId]);

        // Notify every other connected device moved from the temporary account so they seamlessly refresh into targetUserId without signing out
        for (const d of movedDevices) {
          if (d.device_id !== req.auth.deviceId && typeof hub.migrateDeviceSession === 'function') {
            hub.migrateDeviceSession(d.device_id, {
              targetUserId,
              username: targetUser.username,
              googleEmail: identity.email,
            });
          }
        }
        if (typeof hub.broadcastUserEvent === 'function') {
          hub.broadcastUserEvent(
            targetUserId,
            {
              type: 'profile:updated',
              googleEmail: identity.email,
              mergedFromUserId: sourceUserId,
            },
            req.auth.deviceId,
          );
        }

        return res.json({
          linked: true,
          merged: true,
          mergedFromUsername: currentUser?.username || null,
          googleEmail: identity.email,
          token: session.token,
          refreshToken: session.refreshToken,
          expiresInSeconds: session.expiresInSeconds,
          deletionCancelledOnLogin: wasScheduledForDeletion,
          previousDeletionScheduledFor: prevScheduledFor,
          user: {
            userId: targetUser.user_id,
            username: targetUser.username,
            displayName: targetUser.display_name,
            inviteCode: targetUser.invite_code,
            createdAt: targetUser.created_at,
          },
          device: {
            deviceId: currentDevice.device_id,
            name: currentDevice.device_name,
            type: currentDevice.device_type,
            isOnline: false,
            lastSeen: currentDevice.last_seen,
            registeredAt: currentDevice.created_at,
            publicKeyFingerprint: currentDevice.public_key_fingerprint,
            isCurrentDevice: true,
            isRevoked: false,
          },
        });
      }

      const now = new Date().toISOString();
      await db.run(
        `UPDATE users
         SET google_sub = $1, firebase_uid = COALESCE(CAST($2 AS TEXT), firebase_uid), google_email = $3, updated_at = $4
         WHERE user_id = $5`,
        [identity.googleSub, identity.firebaseUid, identity.email, now, req.auth.userId],
      );

      if (typeof hub.broadcastUserEvent === 'function') {
        hub.broadcastUserEvent(
          req.auth.userId,
          {
            type: 'profile:updated',
            googleEmail: identity.email,
          },
          req.auth.deviceId,
        );
      }

      return res.json({
        linked: true,
        merged: false,
        googleEmail: identity.email,
      });
    } catch (err) {
      next(err);
    }
  });

  // --- Play Store Compliance: Data / Account Deletion Request ---

  router.post('/auth/delete-request', requireAuth, async (req, res, next) => {
    try {
      const parsed = deleteRequestSchema.safeParse(req.body || {});
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid deletion request payload', details: parsed.error.flatten() });
      }
      const { scope, confirmUsername } = parsed.data;
      if (scope === 'FULL_ACCOUNT') {
        const normConfirm = normalizeUsername(confirmUsername || '');
        if (!confirmUsername || normConfirm !== req.auth.user.username) {
          return res.status(400).json({
            error: `Type ${req.auth.user.username} to confirm permanent account deletion`,
          });
        }
      }
      const result = await executeUserDataDeletion({
        db,
        hub,
        userId: req.auth.userId,
        scope,
        currentJti: req.auth.jti || null,
        currentTokenExp: req.auth.tokenExp || null,
      });
      return res.json(result);
    } catch (err) {
      next(err);
    }
  });

  return router;
}
