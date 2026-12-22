import crypto from 'node:crypto';
import http from 'node:http';
import express from 'express';
import cors from 'cors';
import helmet from 'helmet';
import { isAllowedCorsOrigin, loadConfig } from './config.js';
import { createDatabase } from './db.js';
import { createAuthMiddleware } from './middleware/auth.js';
import { createRateLimitRegistry } from './middleware/rateLimit.js';
import { createAuthRouter } from './routes/auth.js';
import { purgeExpiredScheduledDeletions } from './routes/deletionHelper.js';
import { createDevicesRouter } from './routes/devices.js';
import { createContactsRouter } from './routes/contacts.js';
import { createGroupsRouter } from './routes/groups.js';
import { createTransfersRouter } from './routes/transfers.js';
import { createLegalRouter } from './routes/legal.js';
import { createSignalingHub } from './ws/signaling.js';
import { createFcmSender } from './notifications/fcm.js';

export async function createTrustDropBackend(configOverrides = {}) {
  const config = loadConfig(configOverrides);
  const db = await createDatabase(config);
  const app = express();
  const rateLimits = createRateLimitRegistry();

  app.set('trust proxy', config.trustProxy);
  app.use(
    helmet({
      crossOriginResourcePolicy: { policy: 'cross-origin' },
    }),
  );
  app.use(
    cors({
      origin: (origin, callback) => callback(null, isAllowedCorsOrigin(origin, config)),
      methods: ['GET', 'POST', 'PATCH', 'DELETE', 'OPTIONS'],
      allowedHeaders: ['Content-Type', 'Authorization'],
      maxAge: 86_400,
    }),
  );
  app.use((req, res, next) => {
    req.requestId = crypto.randomUUID().slice(0, 12);
    res.setHeader('X-Request-Id', req.requestId);
    if (config.enableRequestLogs) {
      const startedAt = process.hrtime.bigint();
      res.on('finish', () => {
        const durationMs = Number(process.hrtime.bigint() - startedAt) / 1e6;
        console.log(
          JSON.stringify({
            timestamp: new Date().toISOString(),
            level: res.statusCode >= 500 ? 'error' : res.statusCode >= 400 ? 'warn' : 'info',
            requestId: req.requestId,
            method: req.method,
            path: req.originalUrl.split('?')[0],
            status: res.statusCode,
            durationMs: Number(durationMs.toFixed(2)),
            ...(req.auth ? { userId: req.auth.userId, deviceId: req.auth.deviceId } : {}),
          }),
        );
      });
    }
    next();
  });
  app.use(express.json({ limit: '512kb' }));

  const fcm = createFcmSender(configOverrides);
  const hub = createSignalingHub({ config, db, pubSubFactory: configOverrides.pubSubFactory || null, fcm });
  await hub.initCluster();
  const requireAuth = createAuthMiddleware({ config, db });

  const strictLimiter = rateLimits.limiter({
    windowMs: 60_000,
    max: Number(configOverrides.authRateLimitMax ?? 30),
    disabled: config.disableRateLimit,
    keyPrefix: 'strict',
  });
  const lookupLimiter = rateLimits.limiter({
    windowMs: 60_000,
    max: Number(configOverrides.lookupRateLimitMax ?? 15),
    disabled: config.disableRateLimit,
    keyPrefix: 'lookup',
  });
  const generalLimiter = rateLimits.limiter({
    windowMs: 60_000,
    max: Number(configOverrides.apiRateLimitMax ?? 180),
    disabled: config.disableRateLimit,
    keyPrefix: 'api',
  });

  app.use('/api/v1/auth', strictLimiter);
  app.use('/api/v1/usernames', strictLimiter);
  app.use('/api/v1/users/lookup', lookupLimiter);
  app.use('/api/v1/devices/tv-pair', strictLimiter);
  app.use('/api/v1', generalLimiter);

  app.get('/.well-known/assetlinks.json', (_req, res) => {
    const rawPrints = String(process.env.ANDROID_SHA256_CERT_FINGERPRINTS || '').trim();
    const fingerprints = rawPrints
      ? rawPrints.split(',').map((s) => s.trim()).filter(Boolean)
      : [];
    res.json([
      {
        relation: [
          'delegate_permission/common.handle_all_urls',
          'delegate_permission/common.get_login_creds',
        ],
        target: {
          namespace: 'android_app',
          package_name: 'com.goutham.trustdrop',
          sha256_cert_fingerprints: fingerprints,
        },
      },
    ]);
  });

  app.get('/api/v1/health', async (_req, res) => {
    try {
      await db.ping();
      return res.json({
        status: 'ok',
        service: 'trustdrop-backend',
        dbDialect: db.dialect,
        dbConnected: true,
        fcmConfigured: fcm.isConfigured,
        relay: hub?.getStats ? hub.getStats() : null,
        timestamp: new Date().toISOString(),
      });
    } catch {
      return res.status(503).json({
        status: 'degraded',
        service: 'trustdrop-backend',
        dbConnected: false,
      });
    }
  });

  app.use('/', createLegalRouter({ db, hub, fcm }));
  app.use('/api/v1', createAuthRouter({ config, configOverrides, db, requireAuth, hub, fcm }));
  app.use('/api/v1', createDevicesRouter({ config, db, requireAuth, hub, fcm }));
  app.use('/api/v1', createContactsRouter({ config, db, requireAuth, hub }));
  app.use('/api/v1', createGroupsRouter({ db, requireAuth, hub }));
  app.use('/api/v1', createTransfersRouter({ config, db, requireAuth, hub }));

  app.use((_req, res) => {
    res.status(404).json({ error: 'Route not found' });
  });

  app.use((err, req, res, _next) => {
    if (err?.type === 'entity.parse.failed' || (err instanceof SyntaxError && 'body' in err)) {
      return res.status(400).json({ error: 'Malformed JSON request body' });
    }
    if (err?.type === 'entity.too.large') {
      return res.status(413).json({ error: 'Request payload too large' });
    }
    console.error(`[trustdrop-backend req=${req.requestId}]`, err);
    return res.status(500).json({ error: 'Internal server error', requestId: req.requestId });
  });

  const cleanupTimer = setInterval(() => {
    purgeExpiredScheduledDeletions(db, hub, fcm)
      .then(() => db.cleanupExpired())
      .catch(() => {});
  }, 5 * 60_000);
  cleanupTimer.unref?.();

  const server = http.createServer(app);
  server.on('upgrade', (req, socket, head) => {
    hub.handleUpgrade(req, socket, head);
  });

  return {
    config,
    db,
    app,
    server,
    hub,
    fcm,
    async listen(port = config.port) {
      await new Promise((resolve) => server.listen(port, resolve));
      const address = server.address();
      return typeof address === 'object' && address ? address.port : port;
    },
    async close() {
      clearInterval(cleanupTimer);
      rateLimits.close();
      await hub.close();
      await new Promise((resolve) => server.close(resolve));
      await db.close();
    },
  };
}
