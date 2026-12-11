import fs from 'node:fs';
import crypto from 'node:crypto';

function b64url(input) {
  return Buffer.from(input)
    .toString('base64')
    .replace(/=/g, '')
    .replace(/\+/g, '-')
    .replace(/\//g, '_');
}

function loadServiceAccount(configOverrides = {}) {
  const raw = String(
    configOverrides.fcmServiceAccountJson ??
      process.env.FCM_SERVICE_ACCOUNT_JSON ??
      '',
  ).trim();
  if (!raw) return null;
  try {
    const jsonText = raw.startsWith('{') ? raw : fs.readFileSync(raw, 'utf8');
    const parsed = JSON.parse(jsonText);
    if (parsed?.project_id && parsed?.client_email && parsed?.private_key) {
      return parsed;
    }
    return null;
  } catch {
    return null;
  }
}

/**
 * Zero-dependency Firebase Cloud Messaging HTTP v1 sender using Google OAuth2
 * Service Account JWT assertions, with optional test sender hook injection.
 */
export function createFcmSender(configOverrides = {}) {
  const customSender = typeof configOverrides.fcmSender === 'function' ? configOverrides.fcmSender : null;
  const customAuthDeleter =
    typeof configOverrides.firebaseAuthDeleter === 'function' ? configOverrides.firebaseAuthDeleter : null;
  const serviceAccount = loadServiceAccount(configOverrides);
  let cachedAccessToken = null;
  let cachedExpiresAtMs = 0;

  async function getAccessToken(scope = 'https://www.googleapis.com/auth/firebase.messaging') {
    if (!serviceAccount) return null;
    if (scope === 'https://www.googleapis.com/auth/firebase.messaging' && cachedAccessToken && Date.now() < cachedExpiresAtMs - 60_000) {
      return cachedAccessToken;
    }
    const nowSec = Math.floor(Date.now() / 1000);
    const header = b64url(JSON.stringify({ alg: 'RS256', typ: 'JWT' }));
    const claims = b64url(
      JSON.stringify({
        iss: serviceAccount.client_email,
        scope,
        aud: 'https://oauth2.googleapis.com/token',
        iat: nowSec,
        exp: nowSec + 3600,
      }),
    );
    const unsigned = `${header}.${claims}`;
    const signature = b64url(
      crypto.sign('RSA-SHA256', Buffer.from(unsigned), serviceAccount.private_key),
    );
    const assertion = `${unsigned}.${signature}`;

    const resp = await fetch('https://oauth2.googleapis.com/token', {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: new URLSearchParams({
        grant_type: 'urn:ietf:params:oauth:grant-type:jwt-bearer',
        assertion,
      }),
    });
    if (!resp.ok) {
      const errText = await resp.text().catch(() => '');
      throw new Error(`FCM OAuth2 token exchange failed (${resp.status}): ${errText}`);
    }
    const json = await resp.json();
    if (scope === 'https://www.googleapis.com/auth/firebase.messaging') {
      cachedAccessToken = json.access_token;
      cachedExpiresAtMs = Date.now() + Number(json.expires_in || 3600) * 1000;
    }
    return json.access_token;
  }

  async function deleteFirebaseAuthUser(firebaseUid) {
    if (customAuthDeleter) {
      return customAuthDeleter(firebaseUid);
    }
    if (!firebaseUid || !serviceAccount) {
      return { deleted: false, reason: !firebaseUid ? 'NO_FIREBASE_UID' : 'FIREBASE_ADMIN_NOT_CONFIGURED' };
    }
    try {
      const accessToken = await getAccessToken('https://www.googleapis.com/auth/identitytoolkit');
      if (!accessToken) return { deleted: false, reason: 'NO_ACCESS_TOKEN' };
      const resp = await fetch(
        `https://identitytoolkit.googleapis.com/v1/projects/${serviceAccount.project_id}/accounts:delete`,
        {
          method: 'POST',
          headers: {
            Authorization: `Bearer ${accessToken}`,
            'Content-Type': 'application/json',
          },
          body: JSON.stringify({ localId: firebaseUid }),
        },
      );
      if (!resp.ok) {
        const txt = await resp.text().catch(() => '');
        return { deleted: false, status: resp.status, detail: txt };
      }
      return { deleted: true };
    } catch (err) {
      return { deleted: false, reason: err?.message || 'FIREBASE_DELETE_FAILED' };
    }
  }

  return {
    get isConfigured() {
      return Boolean(customSender || serviceAccount);
    },
    deleteFirebaseAuthUser,

    async sendHighPriorityData({ token, data }) {
      if (!token) return { sent: false, reason: 'NO_TOKEN' };
      const stringData = {};
      for (const [k, v] of Object.entries(data || {})) {
        if (v !== undefined && v !== null) {
          stringData[String(k)] = typeof v === 'string' ? v : JSON.stringify(v);
        }
      }
      if (customSender) {
        return customSender({ token, data: stringData });
      }
      if (!serviceAccount) {
        return { sent: false, reason: 'FCM_NOT_CONFIGURED' };
      }

      const accessToken = await getAccessToken();
      const endpoint = `https://fcm.googleapis.com/v1/projects/${encodeURIComponent(serviceAccount.project_id)}/messages:send`;
      const resp = await fetch(endpoint, {
        method: 'POST',
        headers: {
          Authorization: `Bearer ${accessToken}`,
          'Content-Type': 'application/json',
        },
        body: JSON.stringify({
          message: {
            token,
            data: stringData,
            android: {
              priority: 'HIGH',
              ttl: '45s',
            },
          },
        }),
      });
      if (!resp.ok) {
        const text = await resp.text().catch(() => '');
        return { sent: false, status: resp.status, error: text.slice(0, 300) };
      }
      return { sent: true };
    },
  };
}
