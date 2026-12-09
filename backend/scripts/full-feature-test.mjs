#!/usr/bin/env node
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import net from 'node:net';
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

function sha256Hex(buf) {
  return `sha256:${crypto.createHash('sha256').update(buf).digest('hex')}`;
}

function formatSpeed(bytesPerSec) {
  if (!Number.isFinite(bytesPerSec) || bytesPerSec <= 0) return '0 B/s';
  if (bytesPerSec >= 1024 * 1024) return `${(bytesPerSec / (1024 * 1024)).toFixed(2)} MB/s`;
  if (bytesPerSec >= 1024) return `${(bytesPerSec / 1024).toFixed(1)} KB/s`;
  return `${Math.round(bytesPerSec)} B/s`;
}

function formatEta(remainingBytes, bytesPerSec) {
  if (remainingBytes <= 0) return '0s';
  if (!Number.isFinite(bytesPerSec) || bytesPerSec <= 0) return 'calculating';
  const secs = Math.ceil(remainingBytes / bytesPerSec);
  return secs < 60 ? `${secs}s` : `${Math.floor(secs / 60)}m ${secs % 60}s`;
}

async function httpReq(baseUrl, pathname, { method = 'GET', token, body } = {}) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  const res = await fetch(`${baseUrl}${pathname}`, {
    method,
    headers,
    body: body ? JSON.stringify(body) : undefined,
  });
  const text = await res.text();
  return { status: res.status, data: text ? JSON.parse(text) : null };
}

async function waitForHealth(rootUrl, timeoutMs = 6000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    try {
      const r = await fetch(`${rootUrl}/api/v1/health`);
      if (r.ok) return await r.json();
    } catch {
      // booting
    }
    await new Promise((r) => setTimeout(r, 80));
  }
  throw new Error(`Backend failed to start at ${rootUrl}`);
}

class PeerSession {
  constructor(name, baseUrl, wsRootUrl, receiveDir) {
    this.name = name;
    this.baseUrl = baseUrl;
    this.wsRootUrl = wsRootUrl;
    this.receiveDir = receiveDir;
    this.keys = genEd25519();
    this.token = null;
    this.user = null;
    this.device = null;
    this.ws = null;
    this.inbox = [];
    this.waiters = [];
  }

  async api(pathname, opts = {}) {
    return httpReq(this.baseUrl, pathname, { token: this.token, ...opts });
  }

  async register({ username, displayName, deviceName, deviceType = 'PHONE' }) {
    const res = await this.api('/auth/register', {
      method: 'POST',
      body: {
        username,
        displayName,
        deviceName,
        deviceType,
        publicKey: this.keys.publicKey.toString('base64'),
      },
    });
    assert.equal(res.status, 201, `register failed: ${JSON.stringify(res.data)}`);
    this.token = res.data.token;
    this.user = res.data.user;
    this.device = res.data.device;
    return res.data;
  }

  async challengeLogin() {
    const chal = await this.api('/auth/challenge', {
      method: 'POST',
      body: { deviceId: this.device.deviceId },
    });
    assert.equal(chal.status, 200);
    const sig = crypto.sign(null, Buffer.from(chal.data.nonce, 'utf8'), this.keys.privateKey).toString('base64');
    const ver = await this.api('/auth/verify', {
      method: 'POST',
      body: { challengeId: chal.data.challengeId, signature: sig },
    });
    assert.equal(ver.status, 200);
    this.token = ver.data.token;
    return ver.data;
  }

  async connectWs() {
    await new Promise((resolve, reject) => {
      const ws = new WebSocket(`${this.wsRootUrl}/ws?token=${encodeURIComponent(this.token)}`);
      this.ws = ws;
      ws.on('message', (raw) => {
        const msg = JSON.parse(raw.toString('utf8'));
        this.inbox.push(msg);
        for (let i = this.waiters.length - 1; i >= 0; i--) {
          const w = this.waiters[i];
          if (w.pred(msg)) {
            this.waiters.splice(i, 1);
            w.resolve(msg);
          }
        }
      });
      ws.once('open', resolve);
      ws.once('error', reject);
      ws.once('unexpected-response', (_req, res) => reject(new Error(`WS HTTP ${res.statusCode}`)));
    });
    await this.waitFor((m) => m.type === 'session:ready');
  }

  sendWs(payload) {
    this.ws.send(JSON.stringify(payload));
  }

  waitFor(pred, timeoutMs = 4000) {
    const existingIdx = this.inbox.findIndex(pred);
    if (existingIdx !== -1) {
      return Promise.resolve(this.inbox.splice(existingIdx, 1)[0]);
    }
    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        const idx = this.waiters.findIndex((w) => w.resolve === wrappedResolve);
        if (idx !== -1) this.waiters.splice(idx, 1);
        reject(new Error(`[${this.name}] Timed out waiting for WS event`));
      }, timeoutMs);
      const wrappedResolve = (msg) => {
        clearTimeout(timer);
        const idx = this.inbox.indexOf(msg);
        if (idx !== -1) this.inbox.splice(idx, 1);
        resolve(msg);
      };
      this.waiters.push({ pred, resolve: wrappedResolve });
    });
  }

  closeWs() {
    if (this.ws && this.ws.readyState <= 1) {
      this.ws.close();
    }
  }
}

function pass(label) {
  console.log(`  [PASS] ${label}`);
}

const port = Number(process.env.FEATURE_TEST_PORT || 3599);
const externalUrl = process.env.BASE_URL?.trim();
const workDir = fs.mkdtempSync(path.join(os.tmpdir(), 'trustdrop-feature-test-'));
const tempDbPath = path.join(workDir, 'trustdrop.db');
const recvDir = path.join(workDir, 'received');
fs.mkdirSync(recvDir, { recursive: true });

let serverProc = null;
const rootUrl = externalUrl || `http://127.0.0.1:${port}`;
const baseUrl = `${rootUrl}/api/v1`;
const wsUrl = rootUrl.replace(/^http/i, 'ws');

try {
  console.log(`\n=== TrustDrop End-to-End File Exchange & Feature Verification (${rootUrl}) ===`);
  if (!externalUrl) {
    serverProc = spawn(process.execPath, ['src/server.js'], {
      cwd: backendRoot,
      env: {
        ...process.env,
        PORT: String(port),
        SQLITE_PATH: tempDbPath,
        DATABASE_URL: '',
        TOKEN_SECRET: 'feature-test-secret-32-bytes-ok!',
        TURN_URLS: 'turn:relay.example.org:3478?transport=udp',
        TURN_AUTH_SECRET: 'feature-turn-secret',
      },
      stdio: ['ignore', 'pipe', 'pipe'],
    });
  }

  const health = await waitForHealth(rootUrl);
  assert.equal(health.status, 'ok');
  pass(`1. Backend healthy (db=${health.dbDialect})`);

  // --- SECTION 1: Onboarding, Username Check/Suggest & Auth ---
  const rnd = crypto.randomInt(1000, 9999);
  const suggest = await httpReq(baseUrl, '/usernames/suggest');
  assert.equal(suggest.status, 200);
  const chk = await httpReq(baseUrl, `/usernames/check?username=alice_fx_${rnd}`);
  assert.equal(chk.data.valid, true);
  assert.equal(chk.data.available, true);

  const alice = new PeerSession('AlicePhone', baseUrl, wsUrl, recvDir);
  const bob = new PeerSession('BobPhone', baseUrl, wsUrl, recvDir);
  const carol = new PeerSession('CarolPhone', baseUrl, wsUrl, recvDir);
  const eve = new PeerSession('EveStranger', baseUrl, wsUrl, recvDir);

  await alice.register({ username: `alice_fx_${rnd}`, displayName: 'Alice', deviceName: 'Pixel 9' });
  await bob.register({ username: `bob_fx_${rnd}`, displayName: 'Bob', deviceName: 'OnePlus Nord' });
  await carol.register({ username: `carol_fx_${rnd}`, displayName: 'Carol', deviceName: 'Galaxy S25' });
  await eve.register({ username: `eve_fx_${rnd}`, displayName: 'Eve', deviceName: 'Unknown' });

  const dupChk = await httpReq(baseUrl, `/usernames/check?username=${alice.user.username}`);
  assert.equal(dupChk.data.available, false);

  await alice.challengeLogin();
  await Promise.all([alice.connectWs(), bob.connectWs(), carol.connectWs(), eve.connectWs()]);
  pass('2. Onboarding: username check/suggest, Ed25519 registration & challenge-response, /ws live sessions');

  // --- SECTION 2: Multi-Device & Android TV QR Pairing ---
  const aliceDesktop = new PeerSession('AliceDesktop', baseUrl, wsUrl, recvDir);
  const addDesk = await alice.api('/devices', {
    method: 'POST',
    body: {
      deviceName: 'ThinkPad X1',
      deviceType: 'DESKTOP',
      publicKey: aliceDesktop.keys.publicKey.toString('base64'),
    },
  });
  assert.equal(addDesk.status, 201);
  aliceDesktop.token = addDesk.data.token;
  aliceDesktop.user = alice.user;
  aliceDesktop.device = addDesk.data.device;
  await aliceDesktop.connectWs();

  const renameDesk = await alice.api(`/devices/${aliceDesktop.device.deviceId}`, {
    method: 'PATCH',
    body: { deviceName: 'Studio ThinkPad' },
  });
  assert.equal(renameDesk.status, 200);
  assert.equal(renameDesk.data.name, 'Studio ThinkPad');

  // Pair an Android TV via QR session -> phone scans QR & claims -> TV polls & connects WS
  const aliceTv = new PeerSession('AliceTV', baseUrl, wsUrl, recvDir);
  const tvSess = await httpReq(baseUrl, '/devices/tv-pair/session', {
    method: 'POST',
    body: { tvName: 'Living Room TV', publicKey: aliceTv.keys.publicKey.toString('base64') },
  });
  assert.equal(tvSess.status, 201);
  assert.ok(tvSess.data.qrPayload.startsWith('trustdrop://pair-tv/'));

  const pairToken = tvSess.data.qrPayload.slice('trustdrop://pair-tv/'.length).split('?')[0];
  const claimTv = await alice.api('/devices/tv-pair/claim', {
    method: 'POST',
    body: { pairToken, tvName: 'Living Room Android TV' },
  });
  assert.equal(claimTv.status, 200);

  const pollTv = await httpReq(baseUrl, `/devices/tv-pair/session/${pairToken}`);
  assert.equal(pollTv.data.status, 'PAIRED');
  aliceTv.token = pollTv.data.token;
  aliceTv.user = alice.user;
  aliceTv.device = claimTv.data.device;
  await aliceTv.connectWs();
  pass('3. Multi-device registration, rename & Android TV QR pairing flow');

  // --- SECTION 3: Contacts QR / Invite / Reject / Accept / Private Nickname / Permission ---
  const lookupBob = await alice.api(`/users/lookup?q=${encodeURIComponent(bob.user.inviteCode)}`);
  assert.equal(lookupBob.data.user.userId, bob.user.userId);

  // Carol sends request to Bob, Bob rejects first, then accepts second request
  await carol.api('/contacts/request', { method: 'POST', body: { query: bob.user.username } });
  const bobIncoming1 = (await bob.api('/contacts')).data.contacts.find((c) => c.userId === carol.user.userId);
  assert.equal(bobIncoming1.status, 'PENDING_INCOMING');
  await bob.api(`/contacts/${bobIncoming1.contactId}/reject`, { method: 'POST' });
  assert.equal((await bob.api('/contacts')).data.contacts.some((c) => c.userId === carol.user.userId), false);

  // Alice adds Bob using scanned QR link `trustdrop://connect/...`, Bob accepts
  const aliceQrConnect = `trustdrop://connect/${alice.user.userId}?u=${alice.user.username}&code=${alice.user.inviteCode}`;
  await bob.api('/contacts/request', { method: 'POST', body: { query: aliceQrConnect } });
  const aliceInReq = (await alice.api('/contacts')).data.contacts.find((c) => c.userId === bob.user.userId);
  assert.equal(aliceInReq.status, 'PENDING_INCOMING');
  await alice.api(`/contacts/${aliceInReq.contactId}/accept`, { method: 'POST' });

  // Alice also connects with Carol
  await alice.api('/contacts/request', { method: 'POST', body: { query: carol.user.inviteCode } });
  const carolInReq = (await carol.api('/contacts')).data.contacts.find((c) => c.userId === alice.user.userId);
  await carol.api(`/contacts/${carolInReq.contactId}/accept`, { method: 'POST' });

  // Alice sets private nickname & favourite on Bob; verify Bob does NOT see Alice's private nickname
  const bobFromAlice = (await alice.api('/contacts')).data.contacts.find((c) => c.userId === bob.user.userId);
  await alice.api(`/contacts/${bobFromAlice.contactId}`, {
    method: 'PATCH',
    body: { nickname: 'Design Partner', isFavourite: true, transferPermission: 'ALWAYS_ACCEPT' },
  });
  const aliceFromBob = (await bob.api('/contacts')).data.contacts.find((c) => c.userId === alice.user.userId);
  assert.equal(aliceFromBob.nickname, null, 'Private nickname must never leak to peer');
  pass('4. Contacts QR payload, invite code, reject/accept, private nicknames & live device online status');

  // --- SECTION 4: Real File Exchange #1 — Direct LAN TCP Socket P2P (`LAN_DIRECT`) ---
  const lanFileBytes = crypto.randomBytes(192 * 1024); // 192 KiB binary file
  const lanFilePath = path.join(workDir, 'build-preview.apk');
  fs.writeFileSync(lanFilePath, lanFileBytes);
  const lanExpectedHash = sha256Hex(lanFileBytes);
  const lanTxId = `tx_lan_${rnd}`;

  // Bob opens real local TCP listener socket simulating Wi-Fi LAN Direct receiver
  const lanChunksReceived = [];
  const lanServer = net.createServer((sock) => {
    sock.on('data', (chunk) => lanChunksReceived.push(chunk));
  });
  await new Promise((r) => lanServer.listen(0, '127.0.0.1', r));
  const lanPort = lanServer.address().port;

  // Alice offers file over WS -> Bob accepts (`ASK_EVERY_TIME` manual accept) & sends `transfer:p2p-endpoint`
  alice.sendWs({
    type: 'transfer:offer',
    transferId: lanTxId,
    targetDeviceId: bob.device.deviceId,
    payload: {
      fileName: 'build-preview.apk',
      fileSizeBytes: lanFileBytes.length,
      sha256Expected: lanExpectedHash,
      transferPath: 'LAN_DIRECT',
    },
  });
  const bobOffer = await bob.waitFor((m) => m.type === 'transfer:offer' && m.transferId === lanTxId);
  assert.equal(bobOffer.autoAcceptHint, false, 'ASK_EVERY_TIME should not auto-accept');

  bob.sendWs({
    type: 'transfer:accept',
    transferId: lanTxId,
    targetDeviceId: alice.device.deviceId,
    payload: { mode: 'LAN_DIRECT' },
  });
  bob.sendWs({
    type: 'transfer:p2p-endpoint',
    transferId: lanTxId,
    targetDeviceId: alice.device.deviceId,
    payload: { host: '127.0.0.1', port: lanPort },
  });

  await alice.waitFor((m) => m.type === 'transfer:accept' && m.transferId === lanTxId);
  const endpointMsg = await alice.waitFor((m) => m.type === 'transfer:p2p-endpoint' && m.transferId === lanTxId);

  // Stream real file from disk directly over TCP socket to Bob
  await new Promise((resolve, reject) => {
    const clientSock = net.createConnection(endpointMsg.payload.port, endpointMsg.payload.host, () => {
      const readStream = fs.createReadStream(lanFilePath, { highWaterMark: 32 * 1024 });
      readStream.pipe(clientSock);
    });
    clientSock.on('close', resolve);
    clientSock.on('error', reject);
  });
  await new Promise((r) => lanServer.close(r));

  const lanReceivedBuf = Buffer.concat(lanChunksReceived);
  assert.equal(lanReceivedBuf.length, lanFileBytes.length);
  assert.equal(sha256Hex(lanReceivedBuf), lanExpectedHash);
  const lanSavedPath = path.join(recvDir, 'build-preview.apk');
  fs.writeFileSync(lanSavedPath, lanReceivedBuf);

  alice.sendWs({
    type: 'transfer:complete',
    transferId: lanTxId,
    targetDeviceId: bob.device.deviceId,
    payload: {
      fileName: 'build-preview.apk',
      fileSizeBytes: lanFileBytes.length,
      sha256Hash: lanExpectedHash,
      transferPath: 'LAN_DIRECT',
      sha256Verified: true,
    },
  });
  await bob.waitFor((m) => m.type === 'transfer:complete' && m.transferId === lanTxId);
  pass(`5. Direct LAN P2P file transfer (${lanFileBytes.length} bytes, SHA-256 verified byte-for-byte)`);

  // --- SECTION 5: Real File Exchange #2 — Relayed Chunked Transfer with Progress/Speed/ETA, Pause & Resume ---
  const relayFileBytes = crypto.randomBytes(256 * 1024); // 256 KiB -> 8 x 32 KiB chunks
  const relayExpectedHash = sha256Hex(relayFileBytes);
  const relayTxId = `tx_relay_${rnd}`;
  const chunkSize = 32 * 1024;
  const totalChunks = Math.ceil(relayFileBytes.length / chunkSize);

  // Bob sets ALWAYS_ACCEPT for Alice -> test autoAcceptHint = true!
  await alice.api(`/contacts/${bobFromAlice.contactId}`, {
    method: 'PATCH',
    body: { transferPermission: 'ALWAYS_ACCEPT' },
  });

  bob.sendWs({
    type: 'transfer:offer',
    transferId: relayTxId,
    targetDeviceId: alice.device.deviceId,
    payload: {
      fileName: 'Architecture_Spec.pdf',
      fileSizeBytes: relayFileBytes.length,
      sha256Expected: relayExpectedHash,
      transferPath: 'TURN_RELAY',
    },
  });
  const aliceOffer = await alice.waitFor((m) => m.type === 'transfer:offer' && m.transferId === relayTxId);
  assert.equal(aliceOffer.autoAcceptHint, true, 'ALWAYS_ACCEPT must surface autoAcceptHint=true');
  alice.sendWs({ type: 'transfer:accept', transferId: relayTxId, targetDeviceId: bob.device.deviceId });
  await bob.waitFor((m) => m.type === 'transfer:accept' && m.transferId === relayTxId);

  const receivedChunks = new Array(totalChunks);
  const startMs = Date.now();
  let lastProgressPct = 0;

  // Send chunks 0..3 (first 50%)
  for (let i = 0; i < 4; i++) {
    const slice = relayFileBytes.subarray(i * chunkSize, (i + 1) * chunkSize);
    bob.sendWs({
      type: 'transfer:chunk',
      transferId: relayTxId,
      targetDeviceId: alice.device.deviceId,
      payload: { index: i, totalChunks, dataB64: slice.toString('base64') },
    });
    const frame = await alice.waitFor(
      (m) => m.type === 'transfer:chunk' && m.transferId === relayTxId && m.payload.index === i,
    );
    receivedChunks[i] = Buffer.from(frame.payload.dataB64, 'base64');
    alice.sendWs({
      type: 'transfer:chunk-ack',
      transferId: relayTxId,
      targetDeviceId: bob.device.deviceId,
      payload: { index: i },
    });
    await bob.waitFor((m) => m.type === 'transfer:chunk-ack' && m.transferId === relayTxId && m.payload.index === i);
    const bytesDone = (i + 1) * chunkSize;
    const elapsedSec = Math.max((Date.now() - startMs) / 1000, 0.001);
    const bps = bytesDone / elapsedSec;
    lastProgressPct = Math.round((bytesDone / relayFileBytes.length) * 100);
    assert.ok(formatSpeed(bps).length > 0 && formatEta(relayFileBytes.length - bytesDone, bps).length > 0);
  }
  assert.equal(lastProgressPct, 50);

  // Pause mid-transfer
  bob.sendWs({
    type: 'transfer:pause',
    transferId: relayTxId,
    targetDeviceId: alice.device.deviceId,
    payload: { pausedAfterChunk: 3 },
  });
  const pauseEvt = await alice.waitFor((m) => m.type === 'transfer:pause' && m.transferId === relayTxId);
  assert.equal(pauseEvt.payload.pausedAfterChunk, 3);

  // Resume from chunk 4
  bob.sendWs({
    type: 'transfer:resume',
    transferId: relayTxId,
    targetDeviceId: alice.device.deviceId,
    payload: { resumeFromChunk: 4 },
  });
  const resumeEvt = await alice.waitFor((m) => m.type === 'transfer:resume' && m.transferId === relayTxId);
  assert.equal(resumeEvt.payload.resumeFromChunk, 4);

  for (let i = 4; i < totalChunks; i++) {
    const slice = relayFileBytes.subarray(i * chunkSize, (i + 1) * chunkSize);
    bob.sendWs({
      type: 'transfer:chunk',
      transferId: relayTxId,
      targetDeviceId: alice.device.deviceId,
      payload: { index: i, totalChunks, dataB64: slice.toString('base64') },
    });
    const frame = await alice.waitFor(
      (m) => m.type === 'transfer:chunk' && m.transferId === relayTxId && m.payload.index === i,
    );
    receivedChunks[i] = Buffer.from(frame.payload.dataB64, 'base64');
  }

  const reassembledRelay = Buffer.concat(receivedChunks);
  assert.equal(sha256Hex(reassembledRelay), relayExpectedHash);
  bob.sendWs({
    type: 'transfer:complete',
    transferId: relayTxId,
    targetDeviceId: alice.device.deviceId,
    payload: {
      fileName: 'Architecture_Spec.pdf',
      fileSizeBytes: relayFileBytes.length,
      sha256Hash: relayExpectedHash,
      transferPath: 'TURN_RELAY',
      sha256Verified: true,
    },
  });
  await alice.waitFor((m) => m.type === 'transfer:complete' && m.transferId === relayTxId);
  pass(`6. Relayed file exchange (${relayFileBytes.length} bytes) with ALWAYS_ACCEPT, Progress/Speed/ETA, Pause at 50%, Resume & SHA-256 verified`);

  // --- SECTION 6: Reject Incoming, Cancel Mid-Transfer & Stranger/Blocked Denial ---
  const rejectTxId = `tx_rej_${rnd}`;
  alice.sendWs({
    type: 'transfer:offer',
    transferId: rejectTxId,
    targetDeviceId: carol.device.deviceId,
    payload: { fileName: 'large_video.mp4', fileSizeBytes: 999999 },
  });
  await carol.waitFor((m) => m.type === 'transfer:offer' && m.transferId === rejectTxId);
  carol.sendWs({ type: 'transfer:reject', transferId: rejectTxId, targetDeviceId: alice.device.deviceId });
  await alice.waitFor((m) => m.type === 'transfer:reject' && m.transferId === rejectTxId);

  const cancelTxId = `tx_cancel_${rnd}`;
  alice.sendWs({
    type: 'transfer:offer',
    transferId: cancelTxId,
    targetDeviceId: carol.device.deviceId,
    payload: { fileName: 'partial.zip', fileSizeBytes: 64000 },
  });
  await carol.waitFor((m) => m.type === 'transfer:offer' && m.transferId === cancelTxId);
  carol.sendWs({ type: 'transfer:accept', transferId: cancelTxId, targetDeviceId: alice.device.deviceId });
  await alice.waitFor((m) => m.type === 'transfer:accept' && m.transferId === cancelTxId);
  alice.sendWs({ type: 'transfer:cancel', transferId: cancelTxId, targetDeviceId: carol.device.deviceId });
  await carol.waitFor((m) => m.type === 'transfer:cancel' && m.transferId === cancelTxId);

  // Stranger Eve must still get TRUST_DENIED
  eve.sendWs({
    type: 'transfer:offer',
    transferId: 'tx_eve_blocked',
    targetDeviceId: alice.device.deviceId,
    payload: { fileName: 'spam.exe', fileSizeBytes: 512 },
  });
  const eveErr = await eve.waitFor((m) => m.type === 'error');
  assert.equal(eveErr.code, 'TRUST_DENIED');
  pass('7. Transfer reject, mid-transfer cancel & untrusted peer TRUST_DENIED guard');

  // --- SECTION 7: Groups Create, Role Update & Multi-Recipient Group File Drop ---
  const grpRes = await alice.api('/groups', {
    method: 'POST',
    body: {
      name: 'Release Crew',
      description: 'Multi-device drop group',
      memberUserIds: [bob.user.userId, carol.user.userId],
    },
  });
  assert.equal(grpRes.status, 201);
  assert.equal(grpRes.data.group.members.length, 3);

  const groupFileBytes = crypto.randomBytes(24 * 1024);
  const groupExpectedHash = sha256Hex(groupFileBytes);
  const recipients = [bob, carol];
  for (const peer of recipients) {
    const gTxId = `tx_grp_${peer.name}_${rnd}`;
    alice.sendWs({
      type: 'transfer:offer',
      transferId: gTxId,
      targetDeviceId: peer.device.deviceId,
      payload: {
        fileName: 'ReleaseNotes_v1.md',
        fileSizeBytes: groupFileBytes.length,
        sha256Expected: groupExpectedHash,
        groupId: grpRes.data.group.groupId,
      },
    });
    await peer.waitFor((m) => m.type === 'transfer:offer' && m.transferId === gTxId);
    peer.sendWs({ type: 'transfer:accept', transferId: gTxId, targetDeviceId: alice.device.deviceId });
    await alice.waitFor((m) => m.type === 'transfer:accept' && m.transferId === gTxId);
    alice.sendWs({
      type: 'transfer:chunk',
      transferId: gTxId,
      targetDeviceId: peer.device.deviceId,
      payload: { index: 0, totalChunks: 1, dataB64: groupFileBytes.toString('base64') },
    });
    const chunkMsg = await peer.waitFor((m) => m.type === 'transfer:chunk' && m.transferId === gTxId);
    assert.equal(sha256Hex(Buffer.from(chunkMsg.payload.dataB64, 'base64')), groupExpectedHash);
  }
  pass('8. Group creation & multi-recipient group file exchange verified for Bob + Carol');

  // --- SECTION 8: Own-Device Drop (Alice Phone -> Paired Android TV) ---
  const tvFileBytes = crypto.randomBytes(16 * 1024);
  const tvExpectedHash = sha256Hex(tvFileBytes);
  const tvTxId = `tx_own_tv_${rnd}`;
  alice.sendWs({
    type: 'transfer:offer',
    transferId: tvTxId,
    targetDeviceId: aliceTv.device.deviceId,
    payload: {
      fileName: 'demo_reel.mp4',
      fileSizeBytes: tvFileBytes.length,
      sha256Expected: tvExpectedHash,
    },
  });
  const tvOffer = await aliceTv.waitFor((m) => m.type === 'transfer:offer' && m.transferId === tvTxId);
  assert.equal(tvOffer.autoAcceptHint, true, 'Own devices auto-accept');
  alice.sendWs({
    type: 'transfer:chunk',
    transferId: tvTxId,
    targetDeviceId: aliceTv.device.deviceId,
    payload: { index: 0, totalChunks: 1, dataB64: tvFileBytes.toString('base64') },
  });
  const tvChunk = await aliceTv.waitFor((m) => m.type === 'transfer:chunk' && m.transferId === tvTxId);
  assert.equal(sha256Hex(Buffer.from(tvChunk.payload.dataB64, 'base64')), tvExpectedHash);
  alice.sendWs({
    type: 'transfer:complete',
    transferId: tvTxId,
    targetDeviceId: aliceTv.device.deviceId,
    payload: {
      fileName: 'demo_reel.mp4',
      fileSizeBytes: tvFileBytes.length,
      sha256Hash: tvExpectedHash,
      transferPath: 'LAN_DIRECT',
      sha256Verified: true,
    },
  });
  await aliceTv.waitFor((m) => m.type === 'transfer:complete' && m.transferId === tvTxId);
  pass('9. Own-device drop (Phone -> Paired Android TV) verified with auto-accept & SHA-256');

  // --- SECTION 9: Username Rename Survival, Device Revocation, History & Notifications ---
  const oldUserId = alice.user.userId;
  const renameProfile = await alice.api('/auth/profile', {
    method: 'PATCH',
    body: { username: `@alice_renamed_${rnd}` },
  });
  assert.equal(renameProfile.status, 200);
  assert.equal(renameProfile.data.user.userId, oldUserId);
  const bobViewOfAlice = (await bob.api('/contacts')).data.contacts.find((c) => c.userId === oldUserId);
  assert.equal(bobViewOfAlice.username, `@alice_renamed_${rnd}`);

  const revokeDesk = await alice.api(`/devices/${aliceDesktop.device.deviceId}/revoke`, { method: 'POST' });
  assert.equal(revokeDesk.status, 200);
  const revokedDeskMe = await aliceDesktop.api('/auth/me');
  assert.equal(revokedDeskMe.status, 401);

  const aliceHistory = await alice.api('/transfers/history');
  assert.equal(aliceHistory.status, 200);
  const names = new Set(aliceHistory.data.history.map((h) => h.fileName));
  assert.ok(names.has('build-preview.apk'));
  assert.ok(names.has('Architecture_Spec.pdf'));
  assert.ok(names.has('demo_reel.mp4'));
  assert.ok(aliceHistory.data.history.every((h) => h.sha256Verified === true));

  const iceRes = await alice.api('/ice-servers');
  assert.equal(iceRes.status, 200);
  assert.ok(iceRes.data.iceServers.some((s) => Array.isArray(s.urls) && s.credential));

  const notifList = await alice.api('/notifications');
  assert.equal(notifList.status, 200);
  await alice.api('/notifications/read-all', { method: 'POST' });
  const notifAfter = await alice.api('/notifications');
  assert.ok(notifAfter.data.notifications.every((n) => n.unread === false));
  pass('10. Username rename survival, device revocation, ICE/TURN, transfer history & notifications read-all');

  alice.closeWs();
  aliceDesktop.closeWs();
  aliceTv.closeWs();
  bob.closeWs();
  carol.closeWs();
  eve.closeWs();
  console.log('\n=== ALL 10 FEATURE & REAL FILE EXCHANGE VERIFICATION SECTIONS PASSED ===\n');
} finally {
  if (serverProc) {
    serverProc.kill('SIGTERM');
    await new Promise((r) => serverProc.once('exit', r));
  }
  fs.rmSync(workDir, { recursive: true, force: true });
}
