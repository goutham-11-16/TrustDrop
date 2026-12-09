import { verifyAccessToken } from '../security/crypto.js';

export function createAuthMiddleware({ config, db }) {
  return async function requireAuth(req, res, next) {
    try {
      const header = req.headers.authorization || '';
      const token = header.startsWith('Bearer ') ? header.slice(7).trim() : '';
      if (!token) {
        return res.status(401).json({ error: 'Missing Bearer authorization token' });
      }
      const claims = verifyAccessToken(token, config.tokenSecret);
      if (!claims || !claims.userId || !claims.deviceId) {
        return res.status(401).json({ error: 'Invalid or expired access token' });
      }
      if (claims.jti) {
        const revokedJwt = await db.get('SELECT jti FROM revoked_tokens WHERE jti = $1', [claims.jti]);
        if (revokedJwt) {
          return res.status(401).json({ error: 'Access token has been revoked' });
        }
      }
      const row = await db.get(
        `SELECT d.device_id, d.user_id, d.device_name, d.device_type, d.revoked_at,
                u.username, u.display_name, u.invite_code, u.created_at AS user_created_at
         FROM devices d
         JOIN users u ON u.user_id = d.user_id
         WHERE d.device_id = $1 AND d.user_id = $2`,
        [claims.deviceId, claims.userId],
      );
      if (!row) {
        return res.status(401).json({ error: 'Unknown device or user session' });
      }
      if (row.revoked_at !== null && row.revoked_at !== undefined) {
        return res.status(401).json({ error: 'Device access has been revoked' });
      }
      req.auth = {
        userId: row.user_id,
        deviceId: row.device_id,
        jti: claims.jti || null,
        tokenExp: claims.exp || null,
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
        },
      };
      next();
    } catch (err) {
      next(err);
    }
  };
}
