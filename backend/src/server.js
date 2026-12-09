import http from 'node:http';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import 'express';
import { createTrustDropBackend } from './createApp.js';

/**
 * Wraps TrustDrop backend lazily inside an http.Server so serverless/Fluid
 * platforms (like Vercel) receive a synchronous server export for both HTTP
 * and WebSocket upgrades without failing on async DB startup during module load.
 */
export function createLazyHttpServer(overrides = {}) {
  let runtimePromise = null;
  const getRuntime = () => {
    if (!runtimePromise) {
      runtimePromise = createTrustDropBackend(overrides).catch((err) => {
        runtimePromise = null;
        throw err;
      });
    }
    return runtimePromise;
  };

  const server = http.createServer(async (req, res) => {
    try {
      const runtime = await getRuntime();
      runtime.app(req, res);
    } catch (err) {
      console.error('[trustdrop-server] initialization failure:', err);
      if (!res.headersSent) {
        res.statusCode = 500;
        res.setHeader('Content-Type', 'application/json');
        res.end(JSON.stringify({ error: 'Backend initialization failed' }));
      }
    }
  });

  server.on('upgrade', async (req, socket, head) => {
    try {
      const runtime = await getRuntime();
      runtime.hub.handleUpgrade(req, socket, head);
    } catch (err) {
      console.error('[trustdrop-server] ws upgrade failure:', err);
      socket.destroy();
    }
  });

  server.closeRuntime = async () => {
    if (runtimePromise) {
      const runtime = await runtimePromise.catch(() => null);
      if (runtime) await runtime.close();
    }
    await new Promise((resolve) => server.close(resolve));
  };

  return server;
}

const isVercel = Boolean(process.env.VERCEL);
const thisFilePath = fileURLToPath(import.meta.url);
const isDirectExecution =
  typeof process.argv[1] === 'string' && path.resolve(process.argv[1]) === thisFilePath;

let exportedServer = null;

if (isVercel) {
  exportedServer = createLazyHttpServer();
} else if (isDirectExecution) {
  const runtime = await createTrustDropBackend();
  const actualPort = await runtime.listen(runtime.config.port);
  console.log(
    `TrustDrop backend listening on http://0.0.0.0:${actualPort} (db=${runtime.db.dialect}, ws=ws://0.0.0.0:${actualPort}/ws)`,
  );

  async function shutdown(signal) {
    console.log(`Received ${signal}, shutting down TrustDrop backend...`);
    await runtime.close();
    process.exit(0);
  }

  process.on('SIGINT', () => shutdown('SIGINT'));
  process.on('SIGTERM', () => shutdown('SIGTERM'));
  exportedServer = runtime.server;
}

export default exportedServer;
