import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { EventEmitter } from 'node:events';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import test from 'node:test';
import WebSocket from 'ws';
import { createTrustDropBackend } from '../src/app.js';
import { loadConfig } from '../src/config.js';
import { buildPgConnectionOptions } from '../src/db.js';
import { createLazyHttpServer } from '../src/server.js';

function newEd25519Key() {
  const { publicKey, privateKey } = crypto.generateKeyPairSync('ed25519');
  return {
    publicKey: publicKey.export({ format: 'der', type: 'spki' }).toString('base64'),
    privateKey,
  };
}

function createInMemoryBusFactory() {
  const emitter = new EventEmitter();
  return async (channel, onMessage) => {
    const handler = (msg) => onMessage(msg);
    emitter.on(channel, handler);
    return {
      async publish(payloadObj) {
        queueMicrotask(() => emitter.emit(channel, payloadObj));
      },
      async close() {
        emitter.off(channel, handler);
      },
    };
  };
}

async function apiJson(url, { method = 'GET', token, body } = {}) {
  const res = await fetch(url, {
    method,
    headers: {
      ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}),
      ...(token ? { Authorization: `Bearer ${token}` } : {}),
    },
    ...(body !== undefined ? { body: JSON.stringify(body) } : {}),
  });
  return { status: res.status, data: await res.json().catch(() => ({})) };
}

function connectWs(baseUrl, token) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(`${baseUrl.replace('http', 'ws')}/ws`, {
      headers: { Authorization: `Bearer ${token}` },
    });
    const frames = [];
    ws.on('message', (raw) => {
      const msg = JSON.parse(raw.toString('utf8'));
      frames.push(msg);
      ws.emit('parsed', msg);
    });
    ws.once('open', () => resolve({ ws, frames }));
    ws.once('error', reject);
  });
}

function waitForFrame(client, type, timeoutMs = 4000) {
  const existing = client.frames.find((f) => f.type === type);
  if (existing) return Promise.resolve(existing);
  return new Promise((resolve, reject) => {
    const timer = setTimeout(() => {
      client.ws.off('parsed', onMsg);
      reject(new Error(`Timed out waiting for WS frame: ${type}`));
    }, timeoutMs);
    function onMsg(msg) {
      if (msg.type === type) {
        clearTimeout(timer);
        client.ws.off('parsed', onMsg);
        resolve(msg);
      }
    }
    client.ws.on('parsed', onMsg);
  });
}

test('Cluster sync: two backend instances share presence, large transfer chunks, and device revocation', async () => {
  const dbPath = path.join(os.tmpdir(), `trustdrop-cluster-${Date.now()}.db`);
  const pubSubFactory = createInMemoryBusFactory();
  const sharedSecret = 'cluster-shared-secret-at-least-32-chars!!';

  const srv1 = await createTrustDropBackend({
    port: 0,
    nodeEnv: 'test',
    sqlitePath: dbPath,
    tokenSecret: sharedSecret,
    disableRateLimit: true,
    disableRequestLogs: true,
    pubSubFactory,
  });
  const srv2 = await createTrustDropBackend({
    port: 0,
    nodeEnv: 'test',
    sqlitePath: dbPath,
    tokenSecret: sharedSecret,
    disableRateLimit: true,
    disableRequestLogs: true,
    pubSubFactory,
  });

  const p1 = await srv1.listen(0);
  const p2 = await srv2.listen(0);
  const url1 = `http://127.0.0.1:${p1}`;
  const url2 = `http://127.0.0.1:${p2}`;

  try {
    const keyA = newEd25519Key();
    const keyB = newEd25519Key();
    const keyA2 = newEd25519Key();

    const regA = await apiJson(`${url1}/api/v1/auth/register`, {
      method: 'POST',
      body: { username: 'srv1_alice', displayName: 'Alice S1', deviceName: 'Phone 1', deviceType: 'PHONE', publicKey: keyA.publicKey },
    });
    assert.equal(regA.status, 201);

    const regB = await apiJson(`${url2}/api/v1/auth/register`, {
      method: 'POST',
      body: { username: 'srv2_bob', displayName: 'Bob S2', deviceName: 'Phone 2', deviceType: 'PHONE', publicKey: keyB.publicKey },
    });
    assert.equal(regB.status, 201);

    // Same user's second device signed on Server 2, using Server 1's shared secret & DB
    const regA2 = await apiJson(`${url2}/api/v1/devices`, {
      method: 'POST',
      token: regA.data.token,
      body: { deviceName: 'TV S2', deviceType: 'ANDROID_TV', publicKey: keyA2.publicKey },
    });
    assert.equal(regA2.status, 201);

    // Establish trust via Server 1 & Server 2
    const reqRes = await apiJson(`${url1}/api/v1/contacts/request`, {
      method: 'POST',
      token: regA.data.token,
      body: { query: regB.data.user.inviteCode },
    });
    assert.equal(reqRes.status, 201);
    const bList = await apiJson(`${url2}/api/v1/contacts`, { token: regB.data.token });
    await apiJson(`${url2}/api/v1/contacts/${bList.data.contacts[0].contactId}/accept`, {
      method: 'POST',
      token: regB.data.token,
    });

    // Alice on Server 1, Bob on Server 2, Alice's TV on Server 2
    const wsA = await connectWs(url1, regA.data.token);
    const wsB = await connectWs(url2, regB.data.token);
    const wsA2 = await connectWs(url2, regA2.data.token);
    await Promise.all([
      waitForFrame(wsA, 'session:ready'),
      waitForFrame(wsB, 'session:ready'),
      waitForFrame(wsA2, 'session:ready'),
    ]);

    // Presence is shared: Server 1 sees Bob's device (connected to Server 2) as online
    const contactsOnS1 = await apiJson(`${url1}/api/v1/contacts`, { token: regA.data.token });
    assert.equal(contactsOnS1.data.contacts[0].devices[0].isOnline, true);

    // Relay offer + large >7KB chunk + complete from Server 1 -> Server 2
    const txId = 'tx_cross_cluster_1';
    const bigBytes = crypto.randomBytes(10_240); // > 7000 bytes base64 exercises ws_relay_queue!
    const expectedHash = `sha256:${crypto.createHash('sha256').update(bigBytes).digest('hex')}`;

    wsA.ws.send(JSON.stringify({
      type: 'transfer:offer',
      transferId: txId,
      targetDeviceId: regB.data.device.deviceId,
      payload: { fileName: 'cluster.bin', fileSizeBytes: bigBytes.length, sha256Expected: expectedHash },
    }));
    const offerOnB = await waitForFrame(wsB, 'transfer:offer');
    assert.equal(offerOnB.payload.fileName, 'cluster.bin');

    wsA.ws.send(JSON.stringify({
      type: 'transfer:chunk',
      transferId: txId,
      targetDeviceId: regB.data.device.deviceId,
      payload: { index: 0, totalChunks: 1, dataB64: bigBytes.toString('base64') },
    }));
    const chunkOnB = await waitForFrame(wsB, 'transfer:chunk');
    assert.equal(Buffer.from(chunkOnB.payload.dataB64, 'base64').equals(bigBytes), true);

    wsA.ws.send(JSON.stringify({
      type: 'transfer:complete',
      transferId: txId,
      targetDeviceId: regB.data.device.deviceId,
      payload: { fileName: 'cluster.bin', fileSizeBytes: bigBytes.length, sha256Hash: expectedHash, sha256Verified: true },
    }));
    await waitForFrame(wsB, 'transfer:complete');

    // Revoking Alice's Server-2 TV from Server 1 disconnects TV's Server-2 socket across instances
    const revokedOnA2 = waitForFrame(wsA2, 'session:revoked');
    const revRes = await apiJson(`${url1}/api/v1/devices/${regA2.data.device.deviceId}/revoke`, {
      method: 'POST',
      token: regA.data.token,
    });
    assert.equal(revRes.status, 200);
    await revokedOnA2;

    wsA.ws.close();
    wsB.ws.close();
    wsA2.ws.close();
  } finally {
    await srv1.close();
    await srv2.close();
    fs.rmSync(dbPath, { force: true });
    fs.rmSync(`${dbPath}-wal`, { force: true });
    fs.rmSync(`${dbPath}-shm`, { force: true });
  }
});

test('postgres config unescapes PG_CA_CERT, caps PG_POOL_MAX, and preserves CA over sslmode=require', () => {
  const cfg = loadConfig({
    nodeEnv: 'production',
    tokenSecret: 'super-secure-random-token-secret-32-chars-minimum',
    databaseUrl: 'postgres://avnadmin:secret@pg-demo.aivencloud.com:12345/defaultdb?sslmode=require',
    pgCaCert: '-----BEGIN CERTIFICATE-----\\nABC123\\n-----END CERTIFICATE-----',
    pgPoolMax: '6',
  });
  assert.equal(cfg.pgPoolMax, 6);
  assert.equal(cfg.pgCaCert, '-----BEGIN CERTIFICATE-----\nABC123\n-----END CERTIFICATE-----');

  const pgOpts = buildPgConnectionOptions(cfg);
  assert.equal(pgOpts.connectionString.includes('sslmode='), false);
  assert.deepEqual(pgOpts.sslConfig, {
    rejectUnauthorized: true,
    ca: '-----BEGIN CERTIFICATE-----\nABC123\n-----END CERTIFICATE-----',
  });
});

test('lazy serverless wrapper handles HTTP REST and WebSocket /ws upgrades', async () => {
  const dbPath = path.join(os.tmpdir(), `trustdrop-vercel-wrap-${Date.now()}.db`);
  const server = createLazyHttpServer({
    nodeEnv: 'test',
    sqlitePath: dbPath,
    disableRateLimit: true,
  });

  try {
    await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
    const { port } = server.address();
    const baseUrl = `http://127.0.0.1:${port}`;

    const health = await apiJson(`${baseUrl}/api/v1/health`);
    assert.equal(health.status, 200);
    assert.equal(health.data.status, 'ok');

    const keys = newEd25519Key();
    const reg = await apiJson(`${baseUrl}/api/v1/auth/register`, {
      method: 'POST',
      body: {
        username: 'vercel_user',
        displayName: 'Vercel User',
        deviceName: 'Vercel Phone',
        deviceType: 'PHONE',
        publicKey: keys.publicKey,
      },
    });
    assert.equal(reg.status, 201);

    const wsClient = await connectWs(baseUrl, reg.data.token);
    const ready = await waitForFrame(wsClient, 'session:ready');
    assert.equal(ready.type, 'session:ready');
    wsClient.ws.close();
  } finally {
    await server.closeRuntime();
    fs.rmSync(dbPath, { force: true });
    fs.rmSync(`${dbPath}-wal`, { force: true });
    fs.rmSync(`${dbPath}-shm`, { force: true });
  }
});
