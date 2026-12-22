import crypto from 'node:crypto';

const ADJECTIVES = ['swift', 'quiet', 'lunar', 'silver', 'amber', 'cobalt', 'slate', 'nord', 'crisp', 'bright'];
const NOUNS = ['lynx', 'falcon', 'orbit', 'beacon', 'ridge', 'harbor', 'prism', 'atlas', 'nova', 'kestrel'];
const CROC_WORDS = [
  'amber', 'anchor', 'atlas', 'beacon', 'breeze', 'canyon', 'cedar', 'cobalt', 'comet', 'coral',
  'crisp', 'delta', 'echo', 'ember', 'falcon', 'fjord', 'forest', 'glacier', 'harbor', 'horizon',
  'indigo', 'island', 'jasper', 'kestrel', 'lagoon', 'lantern', 'lunar', 'maple', 'meadow', 'meteor',
  'mist', 'nebula', 'nord', 'nova', 'oak', 'oasis', 'olive', 'onyx', 'orbit', 'otter',
  'pebble', 'pine', 'planet', 'prism', 'quartz', 'quiet', 'raven', 'ridge', 'river', 'saffron',
  'sage', 'sand', 'sequoia', 'shadow', 'sierra', 'silver', 'slate', 'solar', 'spruce', 'summit',
  'swift', 'thunder', 'timber', 'topaz', 'trail', 'valley', 'velvet', 'voyage', 'willow', 'zephyr',
];
const INVITE_ALPHABET = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789';

/**
 * Generates a croc-style human-friendly room phrase (e.g. "42-amber-falcon-orbit").
 */
export function generateRoomPhrase() {
  const num = crypto.randomInt(10, 100);
  const w1 = CROC_WORDS[crypto.randomInt(0, CROC_WORDS.length)];
  const w2 = CROC_WORDS[crypto.randomInt(0, CROC_WORDS.length)];
  const w3 = CROC_WORDS[crypto.randomInt(0, CROC_WORDS.length)];
  return `${num}-${w1}-${w2}-${w3}`;
}

export function normalizeRoomPhrase(input) {
  return String(input || '')
    .trim()
    .toLowerCase()
    .replace(/\s+/g, '-');
}

export function newId(prefix) {
  return `${prefix}_${crypto.randomUUID().replace(/-/g, '').slice(0, 12)}`;
}

/**
 * Generates a high-entropy 60-bit invite code (TD-XXXX-XXXX-XXXX)
 * using unambiguous Base32 characters so codes cannot be enumerated.
 */
export function generateInviteCode() {
  let chars = '';
  for (let i = 0; i < 12; i++) {
    chars += INVITE_ALPHABET[crypto.randomInt(0, INVITE_ALPHABET.length)];
  }
  return `TD-${chars.slice(0, 4)}-${chars.slice(4, 8)}-${chars.slice(8, 12)}`;
}

/**
 * Generates a high-entropy 120-bit recovery key (TD-REC-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX)
 * usable across uninstalls to recover a TrustDrop identity without external credentials.
 */
export function generateRecoveryKey() {
  let chars = '';
  for (let i = 0; i < 24; i++) {
    chars += INVITE_ALPHABET[crypto.randomInt(0, INVITE_ALPHABET.length)];
  }
  return `TD-REC-${chars.slice(0, 4)}-${chars.slice(4, 8)}-${chars.slice(8, 12)}-${chars.slice(12, 16)}-${chars.slice(16, 20)}-${chars.slice(20, 24)}`;
}

export function normalizeRecoveryKey(input) {
  let raw = String(input || '').trim();
  if (raw.startsWith('trustdrop://recover?')) {
    try {
      const url = new URL(raw);
      raw = url.searchParams.get('key') || raw;
    } catch {
      // fall through
    }
  }
  const clean = raw.toUpperCase().replace(/[^A-Z0-9]/g, '');
  const stripped = clean.startsWith('TDREC') ? clean.slice(5) : clean;
  if (stripped.length < 16) return '';
  return `TDREC:${stripped}`;
}

export function generateLinkCode() {
  const num = crypto.randomInt(100_000, 1_000_000);
  return String(num);
}

export function normalizeLinkCode(input) {
  return String(input || '').replace(/[^0-9]/g, '');
}

export function normalizeUsername(input) {
  let clean = String(input || '').trim().toLowerCase();
  clean = clean.replace(/^@+/, '');
  clean = clean.replace(/[^a-z0-9._]/g, '');
  return `@${clean}`;
}

export function isValidUsername(username) {
  const normalized = normalizeUsername(username);
  return /^@[a-z][a-z0-9._]{2,23}$/.test(normalized);
}

export function generateRandomUsername() {
  const adj = ADJECTIVES[crypto.randomInt(0, ADJECTIVES.length)];
  const noun = NOUNS[crypto.randomInt(0, NOUNS.length)];
  const num = crypto.randomInt(10, 999);
  return `@${adj}_${noun}_${num}`;
}

export function formatPublicKeyFingerprint(publicKey) {
  const hash = crypto.createHash('sha256').update(String(publicKey)).digest('hex').toUpperCase();
  const pairs = [];
  for (let i = 0; i < 16; i += 2) {
    pairs.push(hash.slice(i, i + 2));
  }
  return `ED25519: ${pairs.join(':')}`;
}

const ED25519_SPKI_PREFIX = Buffer.from('302a300506032b6570032100', 'hex');

function decodeBase64Flexible(raw) {
  const clean = String(raw || '').trim().replace(/-/g, '+').replace(/_/g, '/');
  const pad = (4 - (clean.length % 4)) % 4;
  return Buffer.from(clean + '='.repeat(pad), 'base64');
}

/**
 * Verifies an Ed25519 signature produced by Android Keystore, WebCrypto, or Desktop Tink keys.
 * Accepts PEM SPKI, base64/base64url DER SPKI (44 bytes), or raw 32-byte Ed25519 public keys.
 */
export function verifyDeviceSignature(publicKeyInput, nonce, signatureBase64) {
  try {
    const raw = String(publicKeyInput || '').trim();
    let keyObj;
    if (raw.includes('BEGIN PUBLIC KEY')) {
      keyObj = crypto.createPublicKey(raw);
    } else {
      const keyBytes = decodeBase64Flexible(raw);
      const spkiBytes = keyBytes.length === 32 ? Buffer.concat([ED25519_SPKI_PREFIX, keyBytes]) : keyBytes;
      keyObj = crypto.createPublicKey({
        key: spkiBytes,
        format: 'der',
        type: 'spki',
      });
    }
    const sig = decodeBase64Flexible(signatureBase64);
    return crypto.verify(null, Buffer.from(String(nonce), 'utf8'), keyObj, sig);
  } catch {
    return false;
  }
}

function b64urlEncode(bufOrStr) {
  return Buffer.from(bufOrStr)
    .toString('base64')
    .replace(/=/g, '')
    .replace(/\+/g, '-')
    .replace(/\//g, '_');
}

function b64urlDecode(str) {
  const padded = str.replace(/-/g, '+').replace(/_/g, '/') + '='.repeat((4 - (str.length % 4)) % 4);
  return Buffer.from(padded, 'base64').toString('utf8');
}

/**
 * Signs a compact JWT-compatible HMAC-SHA256 access token bound to both userId and deviceId.
 */
export function signAccessToken(payload, secret, ttlSeconds = 900) {
  const nowSec = Math.floor(Date.now() / 1000);
  const fullPayload = {
    jti: newId('jti'),
    ...payload,
    iat: nowSec,
    exp: nowSec + ttlSeconds,
  };
  const header = b64urlEncode(JSON.stringify({ alg: 'HS256', typ: 'JWT' }));
  const body = b64urlEncode(JSON.stringify(fullPayload));
  const signingInput = `${header}.${body}`;
  const sig = b64urlEncode(crypto.createHmac('sha256', secret).update(signingInput).digest());
  return `${signingInput}.${sig}`;
}

export function generateOpaqueRefreshToken() {
  return `tdrt_${crypto.randomBytes(32).toString('base64url')}`;
}

export function hashToken(rawToken) {
  return crypto.createHash('sha256').update(String(rawToken || '')).digest('hex');
}

/**
 * Issues a short-lived access JWT + rotating opaque refresh token stored hashed in refresh_tokens.
 */
export async function issueSessionTokens(dbOrTx, config, userId, deviceId, familyId = newId('fam')) {
  const accessToken = signAccessToken({ userId, deviceId }, config.tokenSecret, config.tokenTtlSeconds);
  const rawRefreshToken = generateOpaqueRefreshToken();
  const tokenId = newId('rt');
  const now = new Date().toISOString();
  const refreshExpiresAt = new Date(Date.now() + config.refreshTokenTtlSeconds * 1000).toISOString();

  await dbOrTx.run(
    `INSERT INTO refresh_tokens (token_id, family_id, user_id, device_id, token_hash, expires_at, created_at)
     VALUES ($1, $2, $3, $4, $5, $6, $7)`,
    [tokenId, familyId, userId, deviceId, hashToken(rawRefreshToken), refreshExpiresAt, now],
  );

  return {
    token: accessToken,
    refreshToken: rawRefreshToken,
    refreshTokenId: tokenId,
    familyId,
    expiresInSeconds: config.tokenTtlSeconds,
  };
}

export function verifyAccessToken(token, secret) {
  try {
    const parts = String(token || '').trim().split('.');
    if (parts.length !== 3) return null;
    const [header, body, sig] = parts;
    const expected = b64urlEncode(crypto.createHmac('sha256', secret).update(`${header}.${body}`).digest());
    const sigBuf = Buffer.from(sig);
    const expBuf = Buffer.from(expected);
    if (sigBuf.length !== expBuf.length || !crypto.timingSafeEqual(sigBuf, expBuf)) {
      return null;
    }
    const decoded = JSON.parse(b64urlDecode(body));
    if (!decoded.exp || decoded.exp < Math.floor(Date.now() / 1000)) {
      return null;
    }
    return decoded;
  } catch {
    return null;
  }
}

export function isRealSha256Hash(hash) {
  if (typeof hash !== 'string') return false;
  const normalized = hash.trim().toLowerCase();
  return normalized.length >= 8 && normalized !== 'sha256:pending';
}

/**
 * Generates short-lived coturn REST-API HMAC-SHA1 TURN credentials for NAT traversal.
 */
export function buildIceServers(config, userId) {
  const servers = config.stunUrls.map((url) => ({ urls: url }));
  if (config.turnUrls.length > 0 && config.turnAuthSecret) {
    const expiry = Math.floor(Date.now() / 1000) + config.turnTtlSeconds;
    const username = `${expiry}:${userId}`;
    const credential = crypto.createHmac('sha1', config.turnAuthSecret).update(username).digest('base64');
    servers.push({
      urls: config.turnUrls,
      username,
      credential,
    });
  }
  return servers;
}
