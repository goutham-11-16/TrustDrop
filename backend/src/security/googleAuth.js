import crypto from 'node:crypto';

const FIREBASE_JWKS_URL =
  'https://www.googleapis.com/service_accounts/v1/jwk/securetoken@system.gserviceaccount.com';
const GOOGLE_JWKS_URL = 'https://www.googleapis.com/oauth2/v3/certs';
const DEFAULT_CLOCK_SKEW_SEC = 60;

const jwksCache = new Map(); // url -> { keysByKid: Map<string, object>, expiresAtMs: number }

export function clearGoogleJwksCache() {
  jwksCache.clear();
}

function decodeJwtPart(segment) {
  return JSON.parse(Buffer.from(segment, 'base64url').toString('utf8'));
}

async function fetchJwksKeys(url, { forceRefresh = false, fetchImpl = fetch } = {}) {
  const cached = jwksCache.get(url);
  if (!forceRefresh && cached && cached.expiresAtMs > Date.now()) {
    return cached.keysByKid;
  }
  const resp = await fetchImpl(url, {
    signal: AbortSignal.timeout(8_000),
  });
  if (!resp.ok) {
    throw new Error(`Failed to fetch public keys (${resp.status})`);
  }
  const cacheControl = String(resp.headers?.get?.('cache-control') || '');
  const maxAgeMatch = cacheControl.match(/max-age=(\d+)/i);
  const ttlSec = maxAgeMatch ? Math.max(60, Number(maxAgeMatch[1])) : 3600;
  const data = await resp.json();
  const keysByKid = new Map();
  for (const jwk of data?.keys || []) {
    if (jwk?.kid) keysByKid.set(jwk.kid, jwk);
  }
  jwksCache.set(url, { keysByKid, expiresAtMs: Date.now() + ttlSec * 1000 });
  return keysByKid;
}

/**
 * Verifies a Firebase Auth ID token or Google Sign-In ID token (RS256)
 * using Google's official JWKS endpoints. Returns normalized `{ googleSub, firebaseUid, email, name }`.
 */
export async function verifyGoogleOrFirebaseToken(idToken, configOverrides = {}) {
  if (typeof configOverrides.googleTokenVerifier === 'function') {
    return configOverrides.googleTokenVerifier(idToken);
  }
  const raw = String(idToken || '').trim();
  const parts = raw.split('.');
  if (parts.length !== 3) {
    throw new Error('Malformed Google/Firebase ID token');
  }

  let header;
  let claims;
  try {
    header = decodeJwtPart(parts[0]);
    claims = decodeJwtPart(parts[1]);
  } catch {
    throw new Error('Invalid Google/Firebase token encoding');
  }

  if (header.alg !== 'RS256' || !header.kid) {
    throw new Error('Unsupported Google token signing algorithm');
  }

  const nowSec = Math.floor(Date.now() / 1000);
  if (!Number.isFinite(claims.exp) || claims.exp + DEFAULT_CLOCK_SKEW_SEC <= nowSec) {
    throw new Error('Google/Firebase sign-in token expired — try again');
  }
  if (Number.isFinite(claims.nbf) && claims.nbf - DEFAULT_CLOCK_SKEW_SEC > nowSec) {
    throw new Error('Google/Firebase sign-in token not active yet');
  }

  const firebaseProjectId = String(
    configOverrides.firebaseProjectId ?? process.env.FIREBASE_PROJECT_ID ?? 'trustdrop-app-1116',
  ).trim();
  const firebaseProjectNumber = String(
    configOverrides.firebaseProjectNumber ?? process.env.FIREBASE_PROJECT_NUMBER ?? '836533628567',
  ).trim();
  const allowedClientIds = String(
    configOverrides.googleClientIds ??
      process.env.GOOGLE_CLIENT_IDS ??
      '836533628567-eisge12pbv1rvpr1nkk2okbg4a702g6r.apps.googleusercontent.com,836533628567-3ij7l77s3r786ggtg7jq2qt8778ocjln.apps.googleusercontent.com',
  )
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean);

  const expectedFirebaseIssuer = `https://securetoken.google.com/${firebaseProjectId}`;
  const isFirebaseToken = claims.iss === expectedFirebaseIssuer;
  const isGoogleToken = claims.iss === 'https://accounts.google.com' || claims.iss === 'accounts.google.com';

  if (isFirebaseToken) {
    if (claims.aud !== firebaseProjectId) {
      throw new Error('Firebase token audience mismatch');
    }
  } else if (isGoogleToken) {
    if (allowedClientIds.length > 0) {
      const aud = String(claims.aud || '').trim();
      const azp = String(claims.azp || '').trim();
      const audAllowed = allowedClientIds.includes(aud);
      const azpProjectAllowed =
        azp &&
        allowedClientIds.includes(azp) &&
        aud.startsWith(`${firebaseProjectNumber}-`) &&
        aud.endsWith('.apps.googleusercontent.com');
      if (!audAllowed && !azpProjectAllowed) {
        throw new Error('Google token audience mismatch');
      }
    }
  } else {
    throw new Error('Untrusted token issuer');
  }

  const jwksUrl = isFirebaseToken
    ? (configOverrides.firebaseJwksUrl || FIREBASE_JWKS_URL)
    : (configOverrides.googleJwksUrl || GOOGLE_JWKS_URL);
  const fetchImpl = typeof configOverrides.jwksFetch === 'function' ? configOverrides.jwksFetch : fetch;

  let keysByKid = await fetchJwksKeys(jwksUrl, { fetchImpl });
  let jwk = keysByKid.get(header.kid);
  if (!jwk) {
    // Google/Firebase rotates JWKS keys periodically before Cache-Control expires.
    keysByKid = await fetchJwksKeys(jwksUrl, { forceRefresh: true, fetchImpl });
    jwk = keysByKid.get(header.kid);
  }
  if (!jwk) {
    throw new Error('Signing certificate not found for Google/Firebase token');
  }

  const pubKey = crypto.createPublicKey({ key: jwk, format: 'jwk' });
  const sigOk = crypto.verify(
    'RSA-SHA256',
    Buffer.from(`${parts[0]}.${parts[1]}`),
    pubKey,
    Buffer.from(parts[2], 'base64url'),
  );
  if (!sigOk) {
    throw new Error('Invalid Google/Firebase token signature');
  }

  const firebaseUid = isFirebaseToken ? String(claims.user_id || claims.sub || '').trim() || null : null;
  const googleIdentities = claims.firebase?.identities?.['google.com'];
  const googleSub = String(
    (Array.isArray(googleIdentities) && googleIdentities[0]) || claims.sub || firebaseUid || '',
  ).trim();
  const email = claims.email ? String(claims.email).trim().toLowerCase() : null;
  const emailVerified = claims.email_verified !== false && String(claims.email_verified || '').toLowerCase() !== 'false';

  if (!googleSub || !email || !emailVerified) {
    throw new Error('Verified Google email address is required');
  }

  return {
    googleSub,
    firebaseUid,
    email,
    name: claims.name ? String(claims.name).trim() : null,
  };
}
