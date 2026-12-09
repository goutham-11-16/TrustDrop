import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { spawn } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import WebSocket from 'ws';
import { loadConfig } from '../src/config.js';
import { createTrustDropBackend } from '../src/app.js';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const backendRoot = path.resolve(__dirname, '..');

function genKey() {
  return crypto.generateKeyPairSync('ed25519', {
    publicKeyEncoding: { type: 'spki', format: 'der' },
    privateKeyEncoding: { type: 'pkcs8', format: 'pem' },
  }).publicKey.toString('base64');
}

async function api(baseUrl, path, { method = 'GET', token, body, rawBody } = {}) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  const res = await fetch(`${baseUrl}${path}`, {
    method,
    headers,
    body: rawBody !== undefined ? rawBody : (body ? JSON.stringify(body) : undefined),
  });
  const text = await res.text();
  return { status: res.status, data: text ? JSON.parse(text) : null, headers: res.headers };
}

function connectWs(wsBaseUrl, token, useHeader = true) {
  return new Promise((resolve, reject) => {
    const url = useHeader ? `${wsBaseUrl}/ws` : `${wsBaseUrl}/ws?token=${encodeURIComponent(token)}`;
    const opts = useHeader ? { headers: { Authorization: `Bearer ${token}` } } : {};
    const ws = new WebSocket(url, opts);
    const inbox = [];
    ws.on('message', (raw) => inbox.push(JSON.parse(raw.toString('utf8'))));
    ws.once('open', () => resolve({ ws, inbox }));
    ws.once('error', reject);
    ws.once('unexpected-response', (_req, res) => reject(new Error(`WS HTTP ${res.statusCode}`)));
  });
}

async function waitEvent(inbox, pred, timeoutMs = 2000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const hit = inbox.find(pred);
    if (hit) return hit;
    await new Promise((r) => setTimeout(r, 20));
  }
  throw new Error(`Timed out waiting for WS event; inbox=${JSON.stringify(inbox)}`);
}

test('C1: Production mode fails fast on missing, short, or placeholder TOKEN_SECRET', () => {
  assert.throws(() => loadConfig({ nodeEnv: 'production', tokenSecret: '' }), /FATAL: TOKEN_SECRET/);
  assert.throws(() => loadConfig({ nodeEnv: 'production', tokenSecret: 'short-secret' }), /FATAL: TOKEN_SECRET/);
  assert.throws(
    () => loadConfig({ nodeEnv: 'production', tokenSecret: 'replace-with-32-byte-random-secret' }),
    /FATAL: TOKEN_SECRET/,
  );
  const valid = loadConfig({
    nodeEnv: 'production',
    tokenSecret: '9a8b7c6d5e4f3a2b1c0d9e8f7a6b5c4d',
  });
  assert.equal(valid.nodeEnv, 'production');
});

test('H1: Rate limiter enforces 429 and ignores spoofed X-Forwarded-For by default', async () => {
  const backend = await createTrustDropBackend({
    sqlitePath: ':memory:',
    authRateLimitMax: 3,
  });
  const port = await backend.listen(0);
  const baseUrl = `http://127.0.0.1:${port}/api/v1`;
  try {
    assert.equal(backend.config.trustProxy, false);
    for (let i = 0; i < 3; i++) {
      const ok = await api(baseUrl, '/usernames/suggest');
      assert.equal(ok.status, 200);
    }
    const throttled = await api(baseUrl, '/usernames/suggest');
    assert.equal(throttled.status, 429);
    assert.ok(Number(throttled.headers.get('retry-after')) >= 1);

    // Spoofing X-Forwarded-For must NOT start a new rate-limit bucket when trustProxy is off
    const spoofed = await fetch(`${baseUrl}/usernames/suggest`, {
      headers: { 'X-Forwarded-For': '203.0.113.99' },
    });
    assert.equal(spoofed.status, 429);
  } finally {
    await backend.close();
  }
});

test('H2, H3, H4, H6, H7 & P1 regressions: TV expiry/one-time, block/unblock bypass, visibility, WS limits, JSON errors', async () => {
  const backend = await createTrustDropBackend({
    sqlitePath: ':memory:',
    disableRateLimit: true,
  });
  const port = await backend.listen(0);
  const baseUrl = `http://127.0.0.1:${port}/api/v1`;
  const wsUrl = `ws://127.0.0.1:${port}`;

  try {
    // Register Alice and Bob
    const a = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: { username: 'sec_alice', displayName: 'Sec Alice', deviceName: 'A1', deviceType: 'PHONE', publicKey: genKey() },
    });
    const b = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: { username: 'sec_bob', displayName: 'Sec Bob', deviceName: 'B1', deviceType: 'PHONE', publicKey: genKey() },
    });
    const tokenA = a.data.token;
    const tokenB = b.data.token;

    // H3: High-entropy invite code & rotation
    const oldCode = b.data.user.inviteCode;
    assert.match(oldCode, /^TD-[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}-[A-HJ-NP-Z2-9]{4}$/);
    const rotated = await api(baseUrl, '/auth/invite-code/rotate', { method: 'POST', token: tokenB });
    assert.equal(rotated.status, 200);
    assert.notEqual(rotated.data.inviteCode, oldCode);
    const oldLookup = await api(baseUrl, `/users/lookup?q=${encodeURIComponent(oldCode)}`, { token: tokenA });
    assert.equal(oldLookup.status, 404);
    const newLookup = await api(baseUrl, `/users/lookup?q=${encodeURIComponent(rotated.data.inviteCode)}`, { token: tokenA });
    assert.equal(newLookup.status, 200);

    // H2a: Claimed TV pairing token is strictly one-time
    const tv1 = await api(baseUrl, '/devices/tv-pair/session', {
      method: 'POST',
      body: { tvName: 'OneTime TV', publicKey: genKey() },
    });
    await api(baseUrl, '/devices/tv-pair/claim', {
      method: 'POST',
      token: tokenA,
      body: { pairToken: tv1.data.pairToken },
    });
    const poll1 = await api(baseUrl, `/devices/tv-pair/session/${tv1.data.pairToken}`);
    assert.equal(poll1.status, 200);
    assert.equal(poll1.data.status, 'PAIRED');
    assert.ok(poll1.data.token);

    const poll2 = await api(baseUrl, `/devices/tv-pair/session/${tv1.data.pairToken}`);
    assert.equal(poll2.status, 410);
    assert.equal(poll2.data.status, 'CONSUMED');

    // H2b: Claimed TV session forced expired in DB MUST return 410 EXPIRED and NO token
    const tv2 = await api(baseUrl, '/devices/tv-pair/session', {
      method: 'POST',
      body: { tvName: 'Expired TV', publicKey: genKey() },
    });
    await api(baseUrl, '/devices/tv-pair/claim', {
      method: 'POST',
      token: tokenA,
      body: { pairToken: tv2.data.pairToken },
    });
    await backend.db.run(
      'UPDATE tv_pair_sessions SET expires_at = $1 WHERE pair_token = $2',
      ['2020-01-01T00:00:00.000Z', tv2.data.pairToken],
    );
    const expiredPoll = await api(baseUrl, `/devices/tv-pair/session/${tv2.data.pairToken}`);
    assert.equal(expiredPoll.status, 410);
    assert.equal(expiredPoll.data.status, 'EXPIRED');
    assert.equal(expiredPoll.data.token, undefined);

    // H6: Block -> Unblock cannot turn PENDING_OUTGOING into ACCEPTED or allow unauthorized group add
    await api(baseUrl, '/contacts/request', {
      method: 'POST',
      token: tokenA,
      body: { query: '@sec_bob' },
    });
    const aPending = (await api(baseUrl, '/contacts', { token: tokenA })).data.contacts[0];
    assert.equal(aPending.status, 'PENDING_OUTGOING');

    const blk = await api(baseUrl, `/contacts/${aPending.contactId}`, {
      method: 'PATCH',
      token: tokenA,
      body: { transferPermission: 'BLOCK' },
    });
    assert.equal(blk.data.status, 'BLOCKED');

    const unblk = await api(baseUrl, `/contacts/${aPending.contactId}`, {
      method: 'PATCH',
      token: tokenA,
      body: { transferPermission: 'ASK_EVERY_TIME' },
    });
    assert.equal(unblk.data.status, 'PENDING_OUTGOING');

    const grpAttempt = await api(baseUrl, '/groups', {
      method: 'POST',
      token: tokenA,
      body: { name: 'Bypass Test', memberUserIds: [b.data.user.userId] },
    });
    assert.equal(grpAttempt.status, 403);

    // H7: Mutual accept, then Alice blocks Bob -> Bob loses visibility of Alice's devices & cannot add to group
    const bIncoming = (await api(baseUrl, '/contacts', { token: tokenB })).data.contacts[0];
    await api(baseUrl, `/contacts/${bIncoming.contactId}/accept`, { method: 'POST', token: tokenB });

    // Confirm Bob sees Alice's devices (Phone + 2 claimed TVs = 3) while mutually accepted
    const bobVisible = (await api(baseUrl, '/contacts', { token: tokenB })).data.contacts[0];
    assert.equal(bobVisible.devices.length, 3);

    // Alice blocks Bob
    await api(baseUrl, `/contacts/${aPending.contactId}`, {
      method: 'PATCH',
      token: tokenA,
      body: { transferPermission: 'BLOCK' },
    });

    const bobHidden = (await api(baseUrl, '/contacts', { token: tokenB })).data.contacts[0];
    assert.equal(bobHidden.devices.length, 0, 'Blocked user must not see blocker devices/fingerprints');

    const bobGroupBlocked = await api(baseUrl, '/groups', {
      method: 'POST',
      token: tokenB,
      body: { name: 'Blocked Member Grp', memberUserIds: [a.data.user.userId] },
    });
    assert.equal(bobGroupBlocked.status, 403);

    // Unblock restores ACCEPTED (not PENDING!) because it WAS mutually accepted pre-block
    const unblkAccepted = await api(baseUrl, `/contacts/${aPending.contactId}`, {
      method: 'PATCH',
      token: tokenA,
      body: { transferPermission: 'ALWAYS_ACCEPT' },
    });
    assert.equal(unblkAccepted.data.status, 'ACCEPTED');

    // Sole group OWNER cannot demote self
    const grp = await api(baseUrl, '/groups', {
      method: 'POST',
      token: tokenA,
      body: { name: 'Owner Guard Group', memberUserIds: [b.data.user.userId] },
    });
    assert.equal(grp.status, 201);
    const selfDemote = await api(
      baseUrl,
      `/groups/${grp.data.group.groupId}/members/${a.data.user.userId}`,
      { method: 'PATCH', token: tokenA, body: { role: 'ADMIN' } },
    );
    assert.equal(selfDemote.status, 400);

    // P1: JSON 400 on malformed JSON, 400 on ?limit=abc, 404 JSON on unknown route
    const badJson = await api(baseUrl, '/auth/register', { method: 'POST', rawBody: '{broken json' });
    assert.equal(badJson.status, 400);
    assert.match(badJson.data.error, /Malformed JSON/i);

    const badLimit = await api(baseUrl, '/transfers/history?limit=abc', { token: tokenA });
    assert.equal(badLimit.status, 400);

    const notFound = await api(baseUrl, '/nonexistent-route', { token: tokenA });
    assert.equal(notFound.status, 404);
    assert.equal(notFound.data.error, 'Route not found');

    // H4 & Offline transfer:complete guard: Connect WS via Authorization Bearer header
    const ws1 = await connectWs(wsUrl, tokenA, true);
    const ws2 = await connectWs(wsUrl, tokenA, true);
    const ws3 = await connectWs(wsUrl, tokenA, true);
    await waitEvent(ws1.inbox, (m) => m.type === 'session:ready');

    // 4th socket on same device exceeds cap -> 429 rejected
    await assert.rejects(() => connectWs(wsUrl, tokenA, true), /HTTP 429/);

    // Invalid Zod WS frame returns INVALID_FRAME
    ws1.ws.send(JSON.stringify({ type: 'transfer:offer', targetDeviceId: 'x' }));
    const invalidFrame = await waitEvent(ws1.inbox, (m) => m.type === 'error' && m.code === 'INVALID_FRAME');
    assert.equal(invalidFrame.code, 'INVALID_FRAME');

    // transfer:complete while target device Bob is offline MUST NOT write fake COMPLETED history
    ws1.ws.send(JSON.stringify({
      type: 'transfer:complete',
      transferId: 'tx_offline_fake',
      targetDeviceId: b.data.device.deviceId,
      payload: { fileName: 'ghost.pdf', fileSizeBytes: 1024, sha256Hash: 'sha256:00', sha256Verified: true },
    }));
    await waitEvent(ws1.inbox, (m) => m.type === 'peer:offline');
    const histAfterOffline = await api(baseUrl, '/transfers/history', { token: tokenA });
    assert.equal(histAfterOffline.data.history.length, 0);

    // Health checks DB ping
    const health = await api(baseUrl, '/health');
    assert.equal(health.status, 200);
    assert.equal(health.data.dbConnected, true);

    ws1.ws.close();
    ws2.ws.close();
    ws3.ws.close();
  } finally {
    await backend.close();
  }
});

test('H4 Crash-Guards, Per-User Cap, Throttling, H6 Accept-vs-Block & H7 Group Masking on Live Server', async () => {
  const workDir = fs.mkdtempSync(path.join(os.tmpdir(), 'trustdrop-sec-live-'));
  const dbPath = path.join(workDir, 'sec.db');
  const port = 3699;
  const rootUrl = `http://127.0.0.1:${port}`;
  const baseUrl = `${rootUrl}/api/v1`;
  const wsUrl = `ws://127.0.0.1:${port}`;

  const proc = spawn(process.execPath, ['src/server.js'], {
    cwd: backendRoot,
    env: {
      ...process.env,
      PORT: String(port),
      SQLITE_PATH: dbPath,
      DATABASE_URL: '',
      TOKEN_SECRET: 'live-security-test-secret-32-bytes-ok',
      DISABLE_RATE_LIMIT: 'true',
    },
    stdio: ['ignore', 'pipe', 'pipe'],
  });

  try {
    // Wait until live server boots
    for (let i = 0; i < 60; i++) {
      try {
        const r = await fetch(`${baseUrl}/health`);
        if (r.ok) break;
      } catch {
        // booting
      }
      await new Promise((r) => setTimeout(r, 80));
    }

    const alice = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: { username: 'live_alice', displayName: 'Live Alice', deviceName: 'A1', deviceType: 'PHONE', publicKey: genKey() },
    });
    const bob = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: { username: 'live_bob', displayName: 'Live Bob', deviceName: 'B1', deviceType: 'PHONE', publicKey: genKey() },
    });
    const carol = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: { username: 'live_carol', displayName: 'Live Carol', deviceName: 'C1', deviceType: 'PHONE', publicKey: genKey() },
    });

    const tokenA = alice.data.token;
    const tokenB = bob.data.token;
    const tokenC = carol.data.token;

    // 1. H6: Bob requests Alice, Bob blocks Alice while pending, Alice accepts -> Bob MUST remain BLOCKED
    await api(baseUrl, '/contacts/request', { method: 'POST', token: tokenB, body: { query: '@live_alice' } });
    const bobPendingRow = (await api(baseUrl, '/contacts', { token: tokenB })).data.contacts[0];
    await api(baseUrl, `/contacts/${bobPendingRow.contactId}`, {
      method: 'PATCH',
      token: tokenB,
      body: { transferPermission: 'BLOCK' },
    });
    const aliceIncomingRow = (await api(baseUrl, '/contacts', { token: tokenA })).data.contacts[0];
    const aliceAccept = await api(baseUrl, `/contacts/${aliceIncomingRow.contactId}/accept`, { method: 'POST', token: tokenA });
    assert.equal(aliceAccept.status, 200);

    const bobAfterAliceAccept = (await api(baseUrl, '/contacts', { token: tokenB })).data.contacts[0];
    assert.equal(bobAfterAliceAccept.status, 'BLOCKED');
    assert.equal(bobAfterAliceAccept.permission, 'BLOCK');
    const aliceViewOfBob = (await api(baseUrl, '/contacts', { token: tokenA })).data.contacts[0];
    assert.equal(aliceViewOfBob.devices.length, 0);

    // 2. H7: Group hydration masks online status/deviceCount when a member is blocked
    await api(baseUrl, '/contacts/request', { method: 'POST', token: tokenA, body: { query: '@live_carol' } });
    const carolIn = (await api(baseUrl, '/contacts', { token: tokenC })).data.contacts[0];
    await api(baseUrl, `/contacts/${carolIn.contactId}/accept`, { method: 'POST', token: tokenC });

    const wsCarol = await connectWs(wsUrl, tokenC, true);
    await waitEvent(wsCarol.inbox, (m) => m.type === 'session:ready');

    const grp = await api(baseUrl, '/groups', {
      method: 'POST',
      token: tokenA,
      body: { name: 'Mask Group', memberUserIds: [carol.data.user.userId] },
    });
    assert.equal(grp.data.group.members.find((m) => m.userId === carol.data.user.userId).isOnline, true);
    assert.equal(grp.data.group.members.find((m) => m.userId === carol.data.user.userId).deviceCount, 1);

    const aliceCarolRow = (await api(baseUrl, '/contacts', { token: tokenA })).data.contacts
      .find((c) => c.userId === carol.data.user.userId);
    await api(baseUrl, `/contacts/${aliceCarolRow.contactId}`, {
      method: 'PATCH',
      token: tokenA,
      body: { transferPermission: 'BLOCK' },
    });

    const grpAfterBlock = (await api(baseUrl, '/groups', { token: tokenA })).data.groups[0];
    const maskedCarol = grpAfterBlock.members.find((m) => m.userId === carol.data.user.userId);
    assert.equal(maskedCarol.isOnline, false);
    assert.equal(maskedCarol.deviceCount, 0);

    // 2b. Residual block durability: blocked user CANNOT delete or reject the blocker's BLOCKED row
    // Alice already accepted Bob (bobAfterAliceAccept is BLOCKED on Bob's side); Alice deletes her own row
    const aliceDeletesOwn = await api(baseUrl, `/contacts/${aliceViewOfBob.contactId}`, {
      method: 'DELETE',
      token: tokenA,
    });
    assert.equal(aliceDeletesOwn.status, 200);
    const bobRowSurvivesDelete = (await api(baseUrl, '/contacts', { token: tokenB })).data.contacts
      .find((c) => c.userId === alice.data.user.userId);
    assert.equal(bobRowSurvivesDelete.status, 'BLOCKED');
    assert.equal(bobRowSurvivesDelete.permission, 'BLOCK');

    // Alice tries to re-request Bob after deleting her row -> MUST fail with 403
    const aliceReReq = await api(baseUrl, '/contacts/request', {
      method: 'POST',
      token: tokenA,
      body: { query: '@live_bob' },
    });
    assert.equal(aliceReReq.status, 403);

    // If Bob now unblocks Alice while Alice's reciprocal row is gone, Bob's stale row is cleared cleanly (no ghost ACCEPTED)
    const bobUnblocksAlice = await api(baseUrl, `/contacts/${bobRowSurvivesDelete.contactId}`, {
      method: 'PATCH',
      token: tokenB,
      body: { transferPermission: 'ASK_EVERY_TIME' },
    });
    assert.equal(bobUnblocksAlice.status, 200);
    assert.equal(bobUnblocksAlice.data.deleted, true);
    assert.equal((await api(baseUrl, '/contacts', { token: tokenB })).data.contacts.some((c) => c.userId === alice.data.user.userId), false);
    const bobFreshReq = await api(baseUrl, '/contacts/request', {
      method: 'POST',
      token: tokenB,
      body: { query: '@live_alice' },
    });
    assert.equal(bobFreshReq.status, 201);
    const aliceAcceptAgain = (await api(baseUrl, '/contacts', { token: tokenA })).data.contacts
      .find((c) => c.userId === bob.data.user.userId);
    await api(baseUrl, `/contacts/${aliceAcceptAgain.contactId}/accept`, { method: 'POST', token: tokenA });

    // Same via reject: Alice blocked Carol (aliceCarolRow is BLOCKED); Carol calls POST /reject on her row
    const carolViewOfAlice = (await api(baseUrl, '/contacts', { token: tokenC })).data.contacts
      .find((c) => c.userId === alice.data.user.userId);
    const carolRejects = await api(baseUrl, `/contacts/${carolViewOfAlice.contactId}/reject`, {
      method: 'POST',
      token: tokenC,
    });
    assert.equal(carolRejects.status, 200);
    const aliceBlockSurvivesReject = (await api(baseUrl, '/contacts', { token: tokenA })).data.contacts
      .find((c) => c.userId === carol.data.user.userId);
    assert.equal(aliceBlockSurvivesReject.status, 'BLOCKED');
    const carolReReq = await api(baseUrl, '/contacts/request', {
      method: 'POST',
      token: tokenC,
      body: { query: '@live_alice' },
    });
    assert.equal(carolReReq.status, 403);

    // 2c. Hash consistency: sha256Verified=true without real sha256Hash (including case/whitespace placeholder variants) rejected in REST & WS
    for (const badHash of ['sha256:pending', 'SHA256:PENDING', '  sha256:pending  ']) {
      const fakeVerifiedHist = await api(baseUrl, '/transfers/history', {
        method: 'POST',
        token: tokenA,
        body: {
          senderDeviceId: alice.data.device.deviceId,
          receiverDeviceId: alice.data.device.deviceId,
          fileName: 'unhashed.pdf',
          fileSizeBytes: 1024,
          sha256Hash: badHash,
          transferPath: 'LAN_DIRECT',
          status: 'COMPLETED',
          sha256Verified: true,
        },
      });
      assert.equal(fakeVerifiedHist.status, 400);
    }

    // 3. H4 Crash Path Tests on live server subprocess
    const wsAlice = await connectWs(wsUrl, tokenA, true);
    await waitEvent(wsAlice.inbox, (m) => m.type === 'session:ready');

    // Crash Probe A: Send oversized frame (> 128 KiB) via another socket on Alice's device
    const wsOversized = await connectWs(wsUrl, tokenA, true);
    await waitEvent(wsOversized.inbox, (m) => m.type === 'session:ready');
    const hugeBlob = 'A'.repeat(160 * 1024);
    const closedPromise = new Promise((resolve) => wsOversized.ws.once('close', (code) => resolve(code)));
    wsOversized.ws.send(JSON.stringify({
      type: 'transfer:chunk',
      transferId: 'tx_huge',
      targetDeviceId: alice.data.device.deviceId,
      payload: { index: 0, totalChunks: 1, dataB64: hugeBlob },
    }));
    await closedPromise;
    assert.equal((await fetch(`${baseUrl}/health`)).status, 200, 'Server MUST survive oversized WS frame');

    // Crash Probe B: Send malformed transfer:complete (non-numeric fileSizeBytes)
    wsAlice.ws.send(JSON.stringify({
      type: 'transfer:complete',
      transferId: 'tx_bad_size',
      targetDeviceId: alice.data.device.deviceId,
      payload: { fileName: 'bad.bin', fileSizeBytes: 'not-a-number', sha256Verified: true },
    }));
    const badPayloadErr = await waitEvent(
      wsAlice.inbox,
      (m) => m.type === 'error' && m.code === 'INVALID_PAYLOAD',
    );
    assert.equal(badPayloadErr.code, 'INVALID_PAYLOAD');
    assert.equal((await fetch(`${baseUrl}/health`)).status, 200, 'Server MUST survive malformed transfer:complete');

    // Crash Probe B2: Send transfer:complete with sha256Verified=true and normalized placeholder hash -> INVALID_PAYLOAD
    wsAlice.ws.send(JSON.stringify({
      type: 'transfer:complete',
      transferId: 'tx_no_hash_verified',
      targetDeviceId: alice.data.device.deviceId,
      payload: { fileName: 'unhashed.bin', fileSizeBytes: 1024, sha256Hash: ' SHA256:PENDING ', sha256Verified: true },
    }));
    const missingHashErr = await waitEvent(
      wsAlice.inbox,
      (m) => m.type === 'error' && m.code === 'INVALID_PAYLOAD' && m !== badPayloadErr,
    );
    assert.equal(missingHashErr.code, 'INVALID_PAYLOAD');

    // Crash Probe C: Send duplicate transfer:complete with the SAME transferId twice
    const dupFrame = JSON.stringify({
      type: 'transfer:complete',
      transferId: 'tx_dup_idempotent',
      targetDeviceId: alice.data.device.deviceId,
      payload: { fileName: 'dup.bin', fileSizeBytes: 1024, sha256Hash: 'sha256:dup', sha256Verified: true },
    });
    wsAlice.ws.send(dupFrame);
    wsAlice.ws.send(dupFrame);
    await waitEvent(wsAlice.inbox, (m) => m.type === 'transfer:complete' && m.transferId === 'tx_dup_idempotent');
    await new Promise((r) => setTimeout(r, 80));
    assert.equal((await fetch(`${baseUrl}/health`)).status, 200, 'Server MUST survive duplicate transferId');
    const hist = await api(baseUrl, '/transfers/history', { token: tokenA });
    assert.equal(hist.data.history.filter((h) => h.transferId === 'tx_dup_idempotent').length, 1);

    // 4. H4 Per-user socket cap (15 total across multiple devices) & message throttling
    const extraSockets = [wsAlice];
    let lastDevToken = null;
    for (let d = 0; d < 5; d++) {
      const dev = await api(baseUrl, '/devices', {
        method: 'POST',
        token: tokenA,
        body: { deviceName: `Extra-${d}`, deviceType: 'DESKTOP', publicKey: genKey() },
      });
      lastDevToken = dev.data.token;
      const devSocketsNeeded = d === 4 ? 2 : 3; // 1 + 3+3+3+3+2 = 15 active sockets
      for (let s = 0; s < devSocketsNeeded; s++) {
        extraSockets.push(await connectWs(wsUrl, lastDevToken, true));
      }
    }
    // 16th socket across user's devices hits per-user cap (even though this device only has 2 < 3)
    await assert.rejects(() => connectWs(wsUrl, lastDevToken, true), /HTTP 429/);

    // Message throttling: burst 260 ping frames -> RATE_LIMITED frame emitted
    for (let i = 0; i < 260; i++) {
      wsAlice.ws.send(JSON.stringify({ type: 'ping' }));
    }
    const rateLimited = await waitEvent(
      wsAlice.inbox,
      (m) => m.type === 'error' && m.code === 'RATE_LIMITED',
    );
    assert.equal(rateLimited.code, 'RATE_LIMITED');

    for (const s of extraSockets) s.ws.close();
    wsCarol.ws.close();
  } finally {
    proc.kill('SIGTERM');
    await new Promise((r) => proc.once('exit', r));
    fs.rmSync(workDir, { recursive: true, force: true });
  }
});

test('Upgrades: refresh token rotation/reuse detection, logout JTI revocation, contact TTL, pagination, size cap & CORS', async () => {
  // 1. Wildcard CORS & bad TTL rejected in production config
  assert.throws(
    () => loadConfig({ nodeEnv: 'production', tokenSecret: 'valid-secret-at-least-32-chars-ok', corsOrigins: '*' }),
    /Wildcard CORS/,
  );

  // 2. Live backend testing refresh tokens, logout JTI revocation, contact TTL, pagination, lookup limit & size cap
  const backend = await createTrustDropBackend({
    sqlitePath: ':memory:',
    authRateLimitMax: 50,
    lookupRateLimitMax: 2,
    contactRequestTtlSeconds: 604800,
  });
  const port = await backend.listen(0);
  const baseUrl = `http://127.0.0.1:${port}/api/v1`;

  try {
    const a = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: { username: 'upg_alice', displayName: 'Alice', deviceName: 'P1', deviceType: 'PHONE', publicKey: genKey() },
    });
    const b = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: { username: 'upg_bob', displayName: 'Bob', deviceName: 'P2', deviceType: 'PHONE', publicKey: genKey() },
    });
    const c = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: { username: 'upg_carol', displayName: 'Carol', deviceName: 'P3', deviceType: 'PHONE', publicKey: genKey() },
    });

    assert.ok(a.data.refreshToken.startsWith('tdrt_'));
    assert.equal(a.data.expiresInSeconds, 900);

    // Refresh token rotation
    const rot1 = await api(baseUrl, '/auth/refresh', {
      method: 'POST',
      body: { refreshToken: a.data.refreshToken },
    });
    assert.equal(rot1.status, 200);
    assert.notEqual(rot1.data.refreshToken, a.data.refreshToken);

    // Reusing old rotated refresh token MUST revoke entire family
    const reuse = await api(baseUrl, '/auth/refresh', {
      method: 'POST',
      body: { refreshToken: a.data.refreshToken },
    });
    assert.equal(reuse.status, 401);
    assert.match(reuse.data.error, /reuse detected/i);

    // Even the newly rotated token from the compromised family is now revoked
    const afterFamilyRevoke = await api(baseUrl, '/auth/refresh', {
      method: 'POST',
      body: { refreshToken: rot1.data.refreshToken },
    });
    assert.equal(afterFamilyRevoke.status, 401);

    // Logout immediately revokes active access JWT jti
    const logout = await api(baseUrl, '/auth/logout', { method: 'POST', token: b.data.token });
    assert.equal(logout.status, 200);
    const afterLogoutMe = await api(baseUrl, '/auth/me', { token: b.data.token });
    assert.equal(afterLogoutMe.status, 401);

    // Lookup strict rate limit (max=2)
    assert.equal((await api(baseUrl, '/users/lookup?q=@upg_bob', { token: a.data.token })).status, 200);
    assert.equal((await api(baseUrl, '/users/lookup?q=@upg_carol', { token: a.data.token })).status, 200);
    assert.equal((await api(baseUrl, '/users/lookup?q=@upg_bob', { token: a.data.token })).status, 429);

    // Clear blocked message & Contact Request 7-day TTL
    await api(baseUrl, '/contacts/request', { method: 'POST', token: a.data.token, body: { query: '@upg_carol' } });
    const carolIn = (await api(baseUrl, '/contacts', { token: c.data.token })).data.contacts[0];
    assert.ok(carolIn.expiresAt);

    // Force expire the pending request and verify accept returns 410 Contact request expired
    await backend.db.run(
      'UPDATE contacts SET expires_at = $1 WHERE contact_id = $2',
      ['2020-01-01T00:00:00.000Z', carolIn.contactId],
    );
    const expiredAccept = await api(baseUrl, `/contacts/${carolIn.contactId}/accept`, {
      method: 'POST',
      token: c.data.token,
    });
    assert.equal(expiredAccept.status, 410);
    assert.match(expiredAccept.data.error, /expired/i);

    // Fresh requests for pagination & clear block message
    await api(baseUrl, '/contacts/request', { method: 'POST', token: a.data.token, body: { query: '@upg_bob' } });
    await api(baseUrl, '/contacts/request', { method: 'POST', token: a.data.token, body: { query: '@upg_carol' } });
    const page1 = await api(baseUrl, '/contacts?limit=1&offset=0', { token: a.data.token });
    const page2 = await api(baseUrl, '/contacts?limit=1&offset=1', { token: a.data.token });
    assert.equal(page1.data.total, 2);
    assert.equal(page1.data.contacts.length, 1);
    assert.equal(page1.data.hasMore, true);
    assert.equal(page2.data.contacts.length, 1);
    assert.equal(page2.data.hasMore, false);
    assert.equal((await api(baseUrl, '/contacts?limit=abc', { token: a.data.token })).status, 400);

    // Clear "You are blocked by this user" message
    const carolIn2 = (await api(baseUrl, '/contacts', { token: c.data.token })).data.contacts[0];
    await api(baseUrl, `/contacts/${carolIn2.contactId}`, {
      method: 'PATCH',
      token: c.data.token,
      body: { transferPermission: 'BLOCK' },
    });
    const blockedReq = await api(baseUrl, '/contacts/request', {
      method: 'POST',
      token: a.data.token,
      body: { query: '@upg_carol' },
    });
    assert.equal(blockedReq.status, 403);
    assert.equal(blockedReq.data.error, 'You are blocked by this user');

    // Transfer history fileSizeBytes cap (> 50 GiB) & idempotent REST transferId
    const oversizedHist = await api(baseUrl, '/transfers/history', {
      method: 'POST',
      token: a.data.token,
      body: {
        senderDeviceId: a.data.device.deviceId,
        receiverDeviceId: a.data.device.deviceId,
        fileName: 'absurd.iso',
        fileSizeBytes: 60 * 1024 * 1024 * 1024,
        sha256Hash: 'sha256:0123456789abcdef',
        transferPath: 'LAN_DIRECT',
        status: 'COMPLETED',
        sha256Verified: true,
      },
    });
    assert.equal(oversizedHist.status, 400);

    const restHist1 = await api(baseUrl, '/transfers/history', {
      method: 'POST',
      token: a.data.token,
      body: {
        transferId: 'tx_rest_idem_1',
        senderDeviceId: a.data.device.deviceId,
        receiverDeviceId: a.data.device.deviceId,
        fileName: 'ok.pdf',
        fileSizeBytes: 2048,
        sha256Hash: 'sha256:0123456789abcdef',
        transferPath: 'LAN_DIRECT',
        status: 'COMPLETED',
        sha256Verified: true,
      },
    });
    assert.equal(restHist1.status, 201);
    const restHist2 = await api(baseUrl, '/transfers/history', {
      method: 'POST',
      token: a.data.token,
      body: {
        transferId: 'tx_rest_idem_1',
        senderDeviceId: a.data.device.deviceId,
        receiverDeviceId: a.data.device.deviceId,
        fileName: 'ok.pdf',
        fileSizeBytes: 2048,
        sha256Hash: 'sha256:0123456789abcdef',
        transferPath: 'LAN_DIRECT',
        status: 'COMPLETED',
        sha256Verified: true,
      },
    });
    assert.equal(restHist2.status, 200);
    assert.equal(restHist2.data.deduplicated, true);
  } finally {
    await backend.close();
  }
});
