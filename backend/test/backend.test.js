import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import WebSocket from 'ws';
import { createTrustDropBackend } from '../src/app.js';

function genEd25519Keypair() {
  return crypto.generateKeyPairSync('ed25519', {
    publicKeyEncoding: { type: 'spki', format: 'der' },
    privateKeyEncoding: { type: 'pkcs8', format: 'pem' },
  });
}

async function api(baseUrl, path, { method = 'GET', token, body } = {}) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  const res = await fetch(`${baseUrl}${path}`, {
    method,
    headers,
    body: body ? JSON.stringify(body) : undefined,
  });
  const data = await res.json();
  return { status: res.status, data };
}

function connectWs(wsBaseUrl, token) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(`${wsBaseUrl}/ws?token=${encodeURIComponent(token)}`);
    const inbox = [];
    ws.on('message', (raw) => {
      inbox.push(JSON.parse(raw.toString('utf8')));
    });
    ws.once('open', () => resolve({ ws, inbox }));
    ws.once('error', reject);
    ws.once('unexpected-response', (_req, res) => {
      reject(new Error(`Unexpected HTTP status ${res.statusCode}`));
    });
  });
}

async function waitForEvent(inbox, predicate, timeoutMs = 2000) {
  const start = Date.now();
  while (Date.now() - start < timeoutMs) {
    const found = inbox.find(predicate);
    if (found) return found;
    await new Promise((r) => setTimeout(r, 20));
  }
  throw new Error(`Timed out waiting for WS event; inbox=${JSON.stringify(inbox)}`);
}

test('TrustDrop Backend end-to-end: auth, Ed25519 login, TV QR pair, contacts, groups, signalling, revocation', async () => {
  const backend = await createTrustDropBackend({
    sqlitePath: ':memory:',
    tokenSecret: 'test-secret-32-bytes-key-material',
    turnUrls: 'turn:relay.trustdrop.test:3478?transport=udp',
    turnAuthSecret: 'coturn-hmac-secret',
  });
  const port = await backend.listen(0);
  const baseUrl = `http://127.0.0.1:${port}/api/v1`;
  const wsUrl = `ws://127.0.0.1:${port}`;

  try {
    // 1. Health & Username checks
    const health = await api(baseUrl, '/health');
    assert.equal(health.status, 200);
    assert.equal(health.data.status, 'ok');
    assert.equal(health.data.dbDialect, 'sqlite');

    const suggest = await api(baseUrl, '/usernames/suggest');
    assert.equal(suggest.status, 200);
    assert.match(suggest.data.username, /^@[a-z0-9._]+$/);

    // 2. Register Alice and Bob with Ed25519 keys
    const aliceKeys = genEd25519Keypair();
    const bobKeys = genEd25519Keypair();
    const eveKeys = genEd25519Keypair();

    const aliceReg = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: {
        username: 'alice_drop',
        displayName: 'Alice',
        deviceName: 'Pixel 9 Pro',
        deviceType: 'PHONE',
        publicKey: aliceKeys.publicKey.toString('base64'),
      },
    });
    assert.equal(aliceReg.status, 201);
    const aliceToken = aliceReg.data.token;
    const aliceId = aliceReg.data.user.userId;
    const aliceDeviceId = aliceReg.data.device.deviceId;
    assert.match(aliceReg.data.user.inviteCode, /^TD-[A-Z2-9]{4}-[A-Z2-9]{4}-[A-Z2-9]{4}$/);

    const bobReg = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: {
        username: 'bob_drop',
        displayName: 'Bob',
        deviceName: 'OnePlus Nord',
        deviceType: 'PHONE',
        publicKey: bobKeys.publicKey.toString('base64'),
      },
    });
    assert.equal(bobReg.status, 201);
    const bobToken = bobReg.data.token;
    const bobId = bobReg.data.user.userId;
    const bobDeviceId = bobReg.data.device.deviceId;

    const eveReg = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: {
        username: 'eve_stranger',
        displayName: 'Eve',
        deviceName: 'Unknown Phone',
        deviceType: 'PHONE',
        publicKey: eveKeys.publicKey.toString('base64'),
      },
    });
    assert.equal(eveReg.status, 201);
    const eveToken = eveReg.data.token;

    // Duplicate username rejected
    const dupCheck = await api(baseUrl, '/usernames/check?username=@alice_drop');
    assert.equal(dupCheck.data.available, false);

    // 3. Challenge-response Ed25519 re-authentication
    const chal = await api(baseUrl, '/auth/challenge', {
      method: 'POST',
      body: { deviceId: aliceDeviceId },
    });
    assert.equal(chal.status, 200);
    const sig = crypto.sign(null, Buffer.from(chal.data.nonce, 'utf8'), aliceKeys.privateKey).toString('base64');
    const verify = await api(baseUrl, '/auth/verify', {
      method: 'POST',
      body: { challengeId: chal.data.challengeId, signature: sig },
    });
    assert.equal(verify.status, 200);
    assert.equal(verify.data.user.userId, aliceId);

    // 4. Connect Alice, Bob, and Eve over WebSocket
    const aliceWs = await connectWs(wsUrl, aliceToken);
    const bobWs = await connectWs(wsUrl, bobToken);
    const eveWs = await connectWs(wsUrl, eveToken);

    await waitForEvent(aliceWs.inbox, (m) => m.type === 'session:ready');
    await waitForEvent(bobWs.inbox, (m) => m.type === 'session:ready');
    await waitForEvent(eveWs.inbox, (m) => m.type === 'session:ready');

    // 5. Stranger Eve MUST be denied signalling to Bob
    eveWs.ws.send(JSON.stringify({
      type: 'transfer:offer',
      transferId: 'tx_blocked_1',
      targetDeviceId: bobDeviceId,
      payload: { fileName: 'malware.apk', fileSizeBytes: 1234 },
    }));
    const denied = await waitForEvent(eveWs.inbox, (m) => m.type === 'error');
    assert.equal(denied.code, 'TRUST_DENIED');

    // 6. Alice adds Bob using QR payload / invite code, Bob accepts
    const reqRes = await api(baseUrl, '/contacts/request', {
      method: 'POST',
      token: aliceToken,
      body: { query: bobReg.data.user.inviteCode },
    });
    assert.equal(reqRes.status, 201);

    const wsReq = await waitForEvent(bobWs.inbox, (m) => m.type === 'contact:request');
    assert.equal(wsReq.fromUser.userId, aliceId);

    const bobContactsBefore = await api(baseUrl, '/contacts', { token: bobToken });
    const incoming = bobContactsBefore.data.contacts.find((c) => c.userId === aliceId);
    assert.equal(incoming.status, 'PENDING_INCOMING');

    const acceptRes = await api(baseUrl, `/contacts/${incoming.contactId}/accept`, {
      method: 'POST',
      token: bobToken,
    });
    assert.equal(acceptRes.status, 200);

    // Bob sets Always Accept & private nickname on Alice
    const patchContact = await api(baseUrl, `/contacts/${incoming.contactId}`, {
      method: 'PATCH',
      token: bobToken,
      body: { nickname: 'Design Partner', transferPermission: 'ALWAYS_ACCEPT', isFavourite: true },
    });
    assert.equal(patchContact.status, 200);
    assert.equal(patchContact.data.nickname, 'Design Partner');

    // 7. Alice changes username; trusted contact & permanent userId MUST survive
    const renameUser = await api(baseUrl, '/auth/profile', {
      method: 'PATCH',
      token: aliceToken,
      body: { username: '@alice_new' },
    });
    assert.equal(renameUser.status, 200);
    assert.equal(renameUser.data.user.userId, aliceId);

    const bobContactsAfterRename = await api(baseUrl, '/contacts', { token: bobToken });
    const aliceFromBob = bobContactsAfterRename.data.contacts.find((c) => c.userId === aliceId);
    assert.equal(aliceFromBob.username, '@alice_new');
    assert.equal(aliceFromBob.status, 'ACCEPTED');

    // 8. Trusted WebRTC signalling & transfer:complete logs history automatically
    aliceWs.ws.send(JSON.stringify({
      type: 'transfer:offer',
      transferId: 'tx_live_1',
      targetDeviceId: bobDeviceId,
      payload: { fileName: 'design-deck.pdf', fileSizeBytes: 512000, sha256Expected: 'sha256:abc123' },
    }));
    const offerEvent = await waitForEvent(bobWs.inbox, (m) => m.type === 'transfer:offer');
    assert.equal(offerEvent.fromDeviceId, aliceDeviceId);
    assert.equal(offerEvent.autoAcceptHint, true);

    aliceWs.ws.send(JSON.stringify({
      type: 'transfer:complete',
      transferId: 'tx_live_1',
      targetDeviceId: bobDeviceId,
      payload: {
        fileName: 'design-deck.pdf',
        fileSizeBytes: 512000,
        sha256Hash: 'sha256:abc123',
        transferPath: 'WEBRTC_P2P',
        sha256Verified: true,
      },
    }));
    await waitForEvent(bobWs.inbox, (m) => m.type === 'transfer:complete');

    const bobHistory = await api(baseUrl, '/transfers/history', { token: bobToken });
    assert.equal(bobHistory.status, 200);
    assert.equal(bobHistory.data.history.length, 1);
    assert.equal(bobHistory.data.history[0].fileName, 'design-deck.pdf');
    assert.equal(bobHistory.data.history[0].sha256Verified, true);

    // 9. Ephemeral coturn ICE server generation
    const ice = await api(baseUrl, '/ice-servers', { token: aliceToken });
    assert.equal(ice.status, 200);
    assert.ok(ice.data.iceServers.some((s) => Array.isArray(s.urls) && s.credential));

    // 10. Android TV QR pairing flow & device revocation
    const tvKeys = genEd25519Keypair();
    const tvSession = await api(baseUrl, '/devices/tv-pair/session', {
      method: 'POST',
      body: { tvName: 'Living Room TV', publicKey: tvKeys.publicKey.toString('base64') },
    });
    assert.equal(tvSession.status, 201);
    assert.ok(tvSession.data.qrPayload.startsWith('trustdrop://pair-tv/'));

    const claim = await api(baseUrl, '/devices/tv-pair/claim', {
      method: 'POST',
      token: aliceToken,
      body: { pairToken: tvSession.data.pairToken, tvName: 'Studio Shield TV' },
    });
    assert.equal(claim.status, 200);
    const tvDeviceId = claim.data.device.deviceId;

    const pollTv = await api(baseUrl, `/devices/tv-pair/session/${tvSession.data.pairToken}`);
    assert.equal(pollTv.data.status, 'PAIRED');
    const tvToken = pollTv.data.token;

    // Revoke TV device and verify future requests & WS fail immediately
    const revoke = await api(baseUrl, `/devices/${tvDeviceId}/revoke`, {
      method: 'POST',
      token: aliceToken,
    });
    assert.equal(revoke.status, 200);

    const revokedMe = await api(baseUrl, '/auth/me', { token: tvToken });
    assert.equal(revokedMe.status, 401);
    await assert.rejects(() => connectWs(wsUrl, tvToken));

    // 11. Groups creation with trusted contact & stranger rejection
    const rejectedGrp = await api(baseUrl, '/groups', {
      method: 'POST',
      token: aliceToken,
      body: { name: 'Bad Squad', memberUserIds: [eveReg.data.user.userId] },
    });
    assert.equal(rejectedGrp.status, 403);

    const grp = await api(baseUrl, '/groups', {
      method: 'POST',
      token: aliceToken,
      body: { name: 'Launch Squad', description: 'Trusted delivery team', memberUserIds: [bobId] },
    });
    assert.equal(grp.status, 201);
    assert.equal(grp.data.group.members.length, 2);

    // 12. Blocking Alice immediately blocks subsequent transfer offers
    const blockRes = await api(baseUrl, `/contacts/${incoming.contactId}`, {
      method: 'PATCH',
      token: bobToken,
      body: { transferPermission: 'BLOCK' },
    });
    assert.equal(blockRes.status, 200);
    assert.equal(blockRes.data.status, 'BLOCKED');

    aliceWs.ws.send(JSON.stringify({
      type: 'transfer:offer',
      transferId: 'tx_after_block',
      targetDeviceId: bobDeviceId,
      payload: { fileName: 'secret.zip', fileSizeBytes: 100 },
    }));
    const blockedErr = await waitForEvent(aliceWs.inbox, (m) => m.type === 'error');
    assert.equal(blockedErr.code, 'TRUST_DENIED');

    // 13. Reused auth challenge is rejected
    const replayVerify = await api(baseUrl, '/auth/verify', {
      method: 'POST',
      body: { challengeId: chal.data.challengeId, signature: sig },
    });
    assert.equal(replayVerify.status, 401);

    aliceWs.ws.close();
    bobWs.ws.close();
    eveWs.ws.close();
  } finally {
    await backend.close();
  }
});
