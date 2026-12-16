const KNOWN_PLACEHOLDER_SECRETS = new Set([
  'trustdrop-dev-secret-change-in-production',
  'replace-with-32-byte-random-secret',
  'change-me-in-production-trustdrop-32-byte-secret',
]);

export const DEFAULT_TRUSTED_WEB_ORIGINS = [
  'https://trustdrop-app-1116.web.app',
  'https://trustdrop-app-1116.firebaseapp.com',
  'https://trustdrop-web.vercel.app',
];

const TRUSTED_WEB_PREVIEW_REGEX = /^https:\/\/trustdrop-web-[a-z0-9-]+\.vercel\.app$/i;

export function isAllowedCorsOrigin(origin, config) {
  if (!origin) return true;
  if (config.corsOrigins.length > 0) {
    return config.corsOrigins.includes(origin);
  }
  if (config.nodeEnv !== 'production') {
    return true;
  }
  return DEFAULT_TRUSTED_WEB_ORIGINS.includes(origin) || TRUSTED_WEB_PREVIEW_REGEX.test(origin);
}

export function loadConfig(overrides = {}) {
  const env = { ...process.env, ...overrides };
  const nodeEnv = String(overrides.nodeEnv ?? env.NODE_ENV ?? 'development').trim();
  const port = Number(overrides.port ?? env.PORT ?? 3000);
  const databaseUrl = String(overrides.databaseUrl ?? env.DATABASE_URL ?? '').trim();
  const sqlitePath = String(
    overrides.sqlitePath ?? env.SQLITE_PATH ?? (env.VERCEL ? '/tmp/trustdrop.db' : './data/trustdrop.db'),
  ).trim();
  const rawSecret = overrides.tokenSecret ?? env.TOKEN_SECRET;
  const tokenSecret = String(
    rawSecret !== undefined ? rawSecret : 'trustdrop-dev-secret-change-in-production',
  ).trim();

  if (nodeEnv === 'production') {
    if (!tokenSecret || tokenSecret.length < 32 || KNOWN_PLACEHOLDER_SECRETS.has(tokenSecret)) {
      throw new Error(
        'FATAL: TOKEN_SECRET must be explicitly set to a unique random secret of at least 32 characters in production',
      );
    }
  }

  const rawStun = overrides.stunUrls ?? env.STUN_URLS ?? 'stun:stun.l.google.com:19302,stun:stun.cloudflare.com:3478';
  const stunUrls = Array.isArray(rawStun)
    ? rawStun
    : String(rawStun).split(',').map((s) => s.trim()).filter(Boolean);

  const rawTurn = overrides.turnUrls ?? env.TURN_URLS ?? '';
  const turnUrls = Array.isArray(rawTurn)
    ? rawTurn
    : String(rawTurn).split(',').map((s) => s.trim()).filter(Boolean);

  const turnAuthSecret = String(overrides.turnAuthSecret ?? env.TURN_AUTH_SECRET ?? '').trim();
  const turnTtlSeconds = Number(overrides.turnTtlSeconds ?? env.TURN_TTL_SECONDS ?? 3600);

  const rawCors = overrides.corsOrigins ?? env.CORS_ORIGINS ?? '';
  const corsOrigins = Array.isArray(rawCors)
    ? rawCors
    : String(rawCors).split(',').map((s) => s.trim()).filter(Boolean);

  if (nodeEnv === 'production' && corsOrigins.includes('*')) {
    throw new Error('FATAL: Wildcard CORS origin (*) is not permitted in production');
  }

  const tokenTtlSeconds = Number(overrides.tokenTtlSeconds ?? env.TOKEN_TTL_SECONDS ?? 900);
  const refreshTokenTtlSeconds = Number(
    overrides.refreshTokenTtlSeconds ?? env.REFRESH_TOKEN_TTL_SECONDS ?? 60 * 60 * 24 * 30,
  );
  const contactRequestTtlSeconds = Number(
    overrides.contactRequestTtlSeconds ?? env.CONTACT_REQUEST_TTL_SECONDS ?? 60 * 60 * 24 * 7,
  );

  if (!Number.isFinite(tokenTtlSeconds) || tokenTtlSeconds <= 0) {
    throw new Error('FATAL: TOKEN_TTL_SECONDS must be a positive number');
  }
  if (!Number.isFinite(refreshTokenTtlSeconds) || refreshTokenTtlSeconds <= 0) {
    throw new Error('FATAL: REFRESH_TOKEN_TTL_SECONDS must be a positive number');
  }

  const pgCaCert = String(overrides.pgCaCert ?? env.PG_CA_CERT ?? '')
    .replace(/\\n/g, '\n')
    .trim();
  const defaultPoolMax = env.VERCEL ? 1 : 4;
  const rawPoolMax = Number(overrides.pgPoolMax ?? env.PG_POOL_MAX ?? defaultPoolMax);
  const pgPoolMax = Number.isFinite(rawPoolMax) && rawPoolMax >= 1 && rawPoolMax <= 50 ? Math.floor(rawPoolMax) : defaultPoolMax;
  const disableRateLimit = Boolean(
    overrides.disableRateLimit ?? (String(env.DISABLE_RATE_LIMIT || '').toLowerCase() === 'true'),
  );
  const enableRequestLogs = Boolean(
    overrides.enableRequestLogs ??
      (nodeEnv !== 'test' && String(env.DISABLE_REQUEST_LOGS || '').toLowerCase() !== 'true'),
  );

  // Default OFF so X-Forwarded-For spoofing cannot bypass IP rate limits when exposed directly.
  // Enable automatically when running behind Vercel's edge proxy unless explicitly disabled.
  const rawTrustProxy = overrides.trustProxy ?? env.TRUST_PROXY ?? (env.VERCEL ? 1 : false);
  let trustProxy = false;
  if (rawTrustProxy === true || String(rawTrustProxy).toLowerCase() === 'true') {
    trustProxy = 1;
  } else if (/^\d+$/.test(String(rawTrustProxy))) {
    const hops = Number(rawTrustProxy);
    trustProxy = hops > 0 ? hops : false;
  } else if (typeof rawTrustProxy === 'string' && rawTrustProxy.trim() && rawTrustProxy.trim() !== 'false') {
    trustProxy = rawTrustProxy.trim();
  }

  return {
    port,
    nodeEnv,
    databaseUrl,
    sqlitePath,
    pgCaCert,
    pgPoolMax,
    tokenSecret,
    tokenTtlSeconds,
    refreshTokenTtlSeconds,
    contactRequestTtlSeconds,
    stunUrls,
    turnUrls,
    turnAuthSecret,
    turnTtlSeconds,
    corsOrigins,
    disableRateLimit,
    enableRequestLogs,
    trustProxy,
  };
}
