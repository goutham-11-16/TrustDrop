#!/usr/bin/env node
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import WebSocket from 'ws';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const backendRoot = path.resolve(__dirname, '..');

function genEd25519() {
  return crypto.generateKeyPairSync('ed25519', {
    publicKeyEncoding: { type: 'spki', format: 'der' },
    privateKeyEncoding: { type: 'pkcs8', format: 'pem' },
  });
}

async function req(baseUrl, pathname, { method = 'GET', token, body } = {}) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  const res = await fetch(`${baseUrl}${pathname}`, {
    method,
    headers,
    body: body ? JSON.stringify(body) : undefined,
  });
  const text = await res.text();
  const data = text ? JSON.parse(text) : null;
  return { status: res.status, data };
}

function openWs(wsUrl, token) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(`${wsUrl}/ws?token=${encodeURIComponent(token)}`);
    const messages = [];
    ws.on('message', (raw) => messages.push(JSON.parse(raw.toString('utf8'))));
    ws.once('open', () => resolve({ ws, messages }));
    ws.once('error', reject);
    ws.once('unexpected-response', (_req, res) => {
      reject(new Error(`WS rejected HTTP ${res.statusCode}`));
    });
  });
}

async function waitMsg(messages, pred, timeoutMs = 2500) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const found = messages.find(pred);
    if (found) return found;
    await new Promise((r) => setTimeout(r, 20));
  }
  throw new Error(`Timed out waiting for WS frame. Received: ${JSON.stringify(messages)}`);
}

async function waitForHealth(baseUrl, timeoutMs = 6000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    try {
      const res = await fetch(`${baseUrl}/api/v1/health`);
      if (res.ok) return await res.json();
    } catch {
      // server still booting
    }
    await new Promise((r) => setTimeout(r, 80));
  }
  throw new Error(`Server did not respond on ${baseUrl}/api/v1/health within ${timeoutMs}ms`);
}

function step(label) {
  console.log(`  [PASS] ${label}`);
}

const port = Number(process.env.SMOKE_PORT || 3499);
const externalUrl = process.env.BASE_URL?.trim();
const tempDbPath = path.join(os.tmpdir(), `trustdrop-smoke-${process.pid}-${Date.now()}.db`);

let serverProc = null;
const rootUrl = externalUrl || `http://127.0.0.1:${port}`;
const baseUrl = `${rootUrl}/api/v1`;
const wsUrl = rootUrl.replace(/^http/i, 'ws');

try {
  console.log(`\nRunning TrustDrop live backend smoke script against ${rootUrl} ...`);
  if (!externalUrl) {
    serverProc = spawn(process.execPath, ['src/server.js'], {
      cwd: backendRoot,
      env: {
        ...process.env,
        PORT: String(port),
        SQLITE_PATH: tempDbPath,
        DATABASE_URL: '',
        TOKEN_SECRET: 'smoke-test-secret-key-32-bytes-ok',
        TURN_URLS: 'turn:relay.example.org:3478?transport=udp',
        TURN_AUTH_SECRET: 'smoke-turn-secret',
      },
      stdio: ['ignore', 'pipe', 'pipe'],
    });
  }

  const health = await waitForHealth(rootUrl);
  assert.equal(health.status, 'ok');
  step(`GET /api/v1/health (db=${health.dbDialect})`);

  const suffix = crypto.randomInt(1000, 9999);
  const aliceUser = `alice_${suffix}`;
  const bobUser = `bob_${suffix}`;

  const suggest = await req(baseUrl, '/usernames/suggest');
  assert.equal(suggest.status, 200);
  const check = await req(baseUrl, `/usernames/check?username=${aliceUser}`);
  assert.equal(check.data.available, true);
  step('GET /usernames/suggest & /usernames/check');

  const aliceKey = genEd25519();
  const bobKey = genEd25519();

  const regA = await req(baseUrl, '/auth/register', {
    method: 'POST',
    body: {
      username: aliceUser,
      displayName: 'Alice Smoke',
      deviceName: 'Pixel Smoke',
      deviceType: 'PHONE',
      publicKey: aliceKey.publicKey.toString('base64'),
    },
  });
  assert.equal(regA.status, 201);
  const regB = await req(baseUrl, '/auth/register', {
    method: 'POST',
    body: {
      username: bobUser,
      displayName: 'Bob Smoke',
      deviceName: 'Nord Smoke',
      deviceType: 'PHONE',
      publicKey: bobKey.publicKey.toString('base64'),
    },
  });
  assert.equal(regB.status, 201);
  step('POST /auth/register (2 accounts with Ed25519 keys)');

  const chal = await req(baseUrl, '/auth/challenge', {
    method: 'POST',
    body: { deviceId: regA.data.device.deviceId },
  });
  const sig = crypto.sign(null, Buffer.from(chal.data.nonce, 'utf8'), aliceKey.privateKey).toString('base64');
  const ver = await req(baseUrl, '/auth/verify', {
    method: 'POST',
    body: { challengeId: chal.data.challengeId, signature: sig },
  });
  assert.equal(ver.status, 200);
  const tokenA = ver.data.token;
  const tokenB = regB.data.token;
  step('POST /auth/challenge & /auth/verify (Ed25519 signature check)');

  const lookup = await req(baseUrl, `/users/lookup?q=${encodeURIComponent(regB.data.user.inviteCode)}`, { token: tokenA });
  assert.equal(lookup.status, 200);
  assert.equal(lookup.data.user.userId, regB.data.user.userId);
  step('GET /users/lookup by invite code');

  const sendReq = await req(baseUrl, '/contacts/request', {
    method: 'POST',
    token: tokenA,
    body: { query: `@${bobUser}` },
  });
  assert.equal(sendReq.status, 201);

  const listB = await req(baseUrl, '/contacts', { token: tokenB });
  const incoming = listB.data.contacts.find((c) => c.userId === regA.data.user.userId);
  assert.equal(incoming.status, 'PENDING_INCOMING');

  const accept = await req(baseUrl, `/contacts/${incoming.contactId}/accept`, {
    method: 'POST',
    token: tokenB,
  });
  assert.equal(accept.status, 200);
  step('POST /contacts/request & /contacts/:id/accept');

  const wsA = await openWs(wsUrl, tokenA);
  const wsB = await openWs(wsUrl, tokenB);
  await waitMsg(wsA.messages, (m) => m.type === 'session:ready');
  await waitMsg(wsB.messages, (m) => m.type === 'session:ready');

  wsA.ws.send(JSON.stringify({ type: 'ping' }));
  await waitMsg(wsA.messages, (m) => m.type === 'pong');

  wsA.ws.send(JSON.stringify({
    type: 'transfer:offer',
    transferId: `tx_smoke_${suffix}`,
    targetDeviceId: regB.data.device.deviceId,
    payload: { fileName: 'smoke.pdf', fileSizeBytes: 20480, sha256Expected: 'sha256:smoke' },
  }));
  const offer = await waitMsg(wsB.messages, (m) => m.type === 'transfer:offer');
  assert.equal(offer.fromUserId, regA.data.user.userId);

  wsA.ws.send(JSON.stringify({
    type: 'transfer:complete',
    transferId: `tx_smoke_${suffix}`,
    targetDeviceId: regB.data.device.deviceId,
    payload: {
      fileName: 'smoke.pdf',
      fileSizeBytes: 20480,
      sha256Hash: 'sha256:smoke',
      transferPath: 'LAN_DIRECT',
      sha256Verified: true,
    },
  }));
  await waitMsg(wsB.messages, (m) => m.type === 'transfer:complete');
  step('WebSocket /ws ping, transfer:offer & transfer:complete relay');

  const hist = await req(baseUrl, '/transfers/history', { token: tokenB });
  assert.equal(hist.status, 200);
  assert.ok(hist.data.history.some((h) => h.fileName === 'smoke.pdf'));

  const ice = await req(baseUrl, '/ice-servers', { token: tokenA });
  assert.equal(ice.status, 200);
  assert.ok(ice.data.iceServers.some((s) => Array.isArray(s.urls) && s.credential));
  step('GET /transfers/history & /ice-servers');

  const tvKey = genEd25519();
  const tvSess = await req(baseUrl, '/devices/tv-pair/session', {
    method: 'POST',
    body: { tvName: 'Smoke Android TV', publicKey: tvKey.publicKey.toString('base64') },
  });
  assert.equal(tvSess.status, 201);
  const claim = await req(baseUrl, '/devices/tv-pair/claim', {
    method: 'POST',
    token: tokenA,
    body: { pairToken: tvSess.data.pairToken },
  });
  assert.equal(claim.status, 200);
  const tvPoll = await req(baseUrl, `/devices/tv-pair/session/${tvSess.data.pairToken}`);
  assert.equal(tvPoll.data.status, 'PAIRED');
  step('Android TV QR pairing session + claim + poll');

  const rev = await req(baseUrl, `/devices/${claim.data.device.deviceId}/revoke`, {
    method: 'POST',
    token: tokenA,
  });
  assert.equal(rev.status, 200);
  const revokedCheck = await req(baseUrl, '/auth/me', { token: tvPoll.data.token });
  assert.equal(revokedCheck.status, 401);
  step('POST /devices/:id/revoke blocks revoked TV token');

  const grp = await req(baseUrl, '/groups', {
    method: 'POST',
    token: tokenA,
    body: { name: 'Smoke Group', memberUserIds: [regB.data.user.userId] },
  });
  assert.equal(grp.status, 201);
  assert.equal(grp.data.group.members.length, 2);

  const notifs = await req(baseUrl, '/notifications', { token: tokenB });
  assert.equal(notifs.status, 200);
  assert.ok(notifs.data.notifications.length >= 1);
  const readAll = await req(baseUrl, '/notifications/read-all', { method: 'POST', token: tokenB });
  assert.equal(readAll.data.markedRead, true);
  step('Groups + Notifications read-all');

  wsA.ws.close();
  wsB.ws.close();
  console.log('\nAll live backend smoke checks passed!\n');
} finally {
  if (serverProc) {
    serverProc.kill('SIGTERM');
    await new Promise((r) => serverProc.once('exit', r));
  }
  for (const suffix of ['', '-wal', '-shm']) {
    fs.rmSync(`${tempDbPath}${suffix}`, { force: true });
  }
}
