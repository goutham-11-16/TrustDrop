import { createTrustDropBackend } from './app.js';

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
