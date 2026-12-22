import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import WebSocket from 'ws';
import { createTrustDropBackend } from '../src/app.js';
import { loadConfig } from '../src/config.js';
import { purgeExpiredScheduledDeletions } from '../src/routes/deletionHelper.js';
import { verifyDeviceSignature } from '../src/security/crypto.js';
import { clearGoogleJwksCache, verifyGoogleOrFirebaseToken } from '../src/security/googleAuth.js';

function genEdKey() {
  return crypto.generateKeyPairSync('ed25519', {
    publicKeyEncoding: { type: 'spki', format: 'der' },
    privateKeyEncoding: { type: 'pkcs8', format: 'pem' },
  }).publicKey.toString('base64');
}

function b64url(buf) {
  return Buffer.from(buf)
    .toString('base64')
    .replace(/=/g, '')
    .replace(/\+/g, '-')
    .replace(/\//g, '_');
}

function encodeCborSimple(val) {
  if (typeof val === 'number') {
    if (val >= 0) {
      if (val < 24) return Buffer.from([val]);
      if (val <= 0xff) return Buffer.from([24, val]);
      const b = Buffer.alloc(3);
      b[0] = 25;
      b.writeUInt16BE(val, 1);
      return b;
    }
    const n = -1 - val;
    if (n < 24) return Buffer.from([0x20 | n]);
    if (n <= 0xff) return Buffer.from([0x20 | 24, n]);
    const b = Buffer.alloc(3);
    b[0] = 0x20 | 25;
    b.writeUInt16BE(n, 1);
    return b;
  }
  if (typeof val === 'string') {
    const strBuf = Buffer.from(val, 'utf8');
    if (strBuf.length < 24) return Buffer.concat([Buffer.from([0x60 | strBuf.length]), strBuf]);
    return Buffer.concat([Buffer.from([0x60 | 24, strBuf.length]), strBuf]);
  }
  if (Buffer.isBuffer(val)) {
    if (val.length < 24) return Buffer.concat([Buffer.from([0x40 | val.length]), val]);
    if (val.length <= 0xff) return Buffer.concat([Buffer.from([0x40 | 24, val.length]), val]);
    const hdr = Buffer.alloc(3);
    hdr[0] = 0x40 | 25;
    hdr.writeUInt16BE(val.length, 1);
    return Buffer.concat([hdr, val]);
  }
  if (val instanceof Map) {
    const parts = [Buffer.from([0xa0 | val.size])];
    for (const [k, v] of val.entries()) {
      parts.push(encodeCborSimple(k), encodeCborSimple(v));
    }
    return Buffer.concat(parts);
  }
  throw new Error('Unsupported test CBOR type');
}

async function api(baseUrl, path, { method = 'GET', token, body } = {}) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  const res = await fetch(`${baseUrl}${path}`, {
    method,
    headers,
    body: body !== undefined ? JSON.stringify(body) : undefined,
  });
  return { status: res.status, data: await res.json() };
}

test('Account Recovery: Recovery Key/QR, Approve from Other Device, and Android Passkey login', async () => {
  const backend = await createTrustDropBackend({
    sqlitePath: ':memory:',
    disableRateLimit: true,
  });
  const port = await backend.listen(0);
  const rootUrl = `http://127.0.0.1:${port}`;
  const baseUrl = `${rootUrl}/api/v1`;

  try {
    // Verify /.well-known/assetlinks.json exists
    const assetRes = await fetch(`${rootUrl}/.well-known/assetlinks.json`);
    assert.equal(assetRes.status, 200);
    const assetJson = await assetRes.json();
    assert.equal(assetJson[0].target.package_name, 'com.goutham.trustdrop');

    // 1. Register user and receive one-time Recovery Key
    const reg = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: {
        username: 'restore_hero',
        displayName: 'Restore Hero',
        deviceName: 'Pixel 9 Pro',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(reg.status, 201);
    assert.ok(reg.data.recoveryKey.startsWith('TD-REC-'));
    const origUserId = reg.data.user.userId;

    // 2. Wrong recovery key rejected
    const badRec = await api(baseUrl, '/auth/recover', {
      method: 'POST',
      body: {
        usernameOrHandle: '@restore_hero',
        recoveryKey: 'TD-REC-AAAA-BBBB-CCCC-DDDD-EEEE-FFFF',
        deviceName: 'Reinstalled Phone',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(badRec.status, 401);

    // 3. Valid recovery key attaches fresh device to same userId
    const goodRec = await api(baseUrl, '/auth/recover', {
      method: 'POST',
      body: {
        usernameOrHandle: '@restore_hero',
        recoveryKey: reg.data.recoveryKey,
        deviceName: 'Reinstalled Phone',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(goodRec.status, 200);
    assert.equal(goodRec.data.user.userId, origUserId);
    assert.notEqual(goodRec.data.device.deviceId, reg.data.device.deviceId);
    assert.ok(goodRec.data.token);

    // 4. Rotate recovery key -> old key stops working, QR works cleanly
    const rotated = await api(baseUrl, '/auth/recovery-key/rotate', {
      method: 'POST',
      token: goodRec.data.token,
    });
    assert.equal(rotated.status, 200);
    assert.ok(rotated.data.qrPayload.startsWith('trustdrop://recover?'));

    const oldRecRetry = await api(baseUrl, '/auth/recover', {
      method: 'POST',
      body: {
        usernameOrHandle: '@restore_hero',
        recoveryKey: reg.data.recoveryKey,
        deviceName: 'Phone 3',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(oldRecRetry.status, 401);

    const qrRec = await api(baseUrl, '/auth/recover', {
      method: 'POST',
      body: {
        usernameOrHandle: '@restore_hero',
        recoveryKey: rotated.data.qrPayload,
        deviceName: 'Phone 3 QR',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(qrRec.status, 200);
    assert.equal(qrRec.data.user.userId, origUserId);

    // 5. "Approve from Other Device" using 6-digit code & one-time poll
    const linkStart = await api(baseUrl, '/auth/link/start', {
      method: 'POST',
      body: {
        deviceName: 'Tablet Reinstall',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(linkStart.status, 201);
    assert.equal(linkStart.data.linkCode.length, 6);

    const pendingPoll = await api(
      baseUrl,
      `/auth/link/${linkStart.data.linkId}?linkToken=${encodeURIComponent(linkStart.data.linkToken)}`,
    );
    assert.equal(pendingPoll.status, 200);
    assert.equal(pendingPoll.data.status, 'PENDING');

    const approved = await api(baseUrl, '/auth/link/approve', {
      method: 'POST',
      token: reg.data.token,
      body: { linkTokenOrCode: linkStart.data.linkCode },
    });
    assert.equal(approved.status, 200);
    assert.equal(approved.data.approved, true);

    const approvedPoll = await api(
      baseUrl,
      `/auth/link/${linkStart.data.linkId}?linkToken=${encodeURIComponent(linkStart.data.linkToken)}`,
    );
    assert.equal(approvedPoll.status, 200);
    assert.equal(approvedPoll.data.status, 'APPROVED');
    assert.equal(approvedPoll.data.user.userId, origUserId);
    assert.ok(approvedPoll.data.token);

    // Second poll fails with 410 CONSUMED
    const replayPoll = await api(
      baseUrl,
      `/auth/link/${linkStart.data.linkId}?linkToken=${encodeURIComponent(linkStart.data.linkToken)}`,
    );
    assert.equal(replayPoll.status, 410);

    // 6. Android Passkey (WebAuthn ES256 P-256) registration + 1-tap restore
    const pkRegOpts = await api(baseUrl, '/auth/passkey/register/options', {
      method: 'POST',
      token: reg.data.token,
    });
    assert.equal(pkRegOpts.status, 200);
    const rpId = pkRegOpts.data.options.rp.id;
    const regChallenge = pkRegOpts.data.options.challenge;

    const ecPair = crypto.generateKeyPairSync('ec', { namedCurve: 'P-256' });
    const spkiDer = ecPair.publicKey.export({ type: 'spki', format: 'der' });
    // Uncompressed EC point starts with 0x04 followed by 32-byte X and 32-byte Y (last 64 bytes of P-256 SPKI)
    const xCoord = spkiDer.subarray(spkiDer.length - 64, spkiDer.length - 32);
    const yCoord = spkiDer.subarray(spkiDer.length - 32);
    const coseMap = new Map([
      [1, 2],
      [3, -7],
      [-1, 1],
      [-2, xCoord],
      [-3, yCoord],
    ]);
    const coseBytes = encodeCborSimple(coseMap);
    const credIdBytes = crypto.randomBytes(32);
    const rpHash = crypto.createHash('sha256').update(rpId).digest();
    const credIdLenBuf = Buffer.alloc(2);
    credIdLenBuf.writeUInt16BE(credIdBytes.length, 0);
    const authDataReg = Buffer.concat([
      rpHash,
      Buffer.from([0x41]), // UP + AT
      Buffer.alloc(4), // signCount = 0
      Buffer.alloc(16), // aaguid
      credIdLenBuf,
      credIdBytes,
      coseBytes,
    ]);
    const attObj = encodeCborSimple(
      new Map([
        ['fmt', 'none'],
        ['attStmt', new Map()],
        ['authData', authDataReg],
      ]),
    );
    const clientDataReg = Buffer.from(
      JSON.stringify({
        type: 'webauthn.create',
        challenge: regChallenge,
        origin: `https://${rpId}`,
      }),
    );

    const pkRegVerify = await api(baseUrl, '/auth/passkey/register/verify', {
      method: 'POST',
      token: reg.data.token,
      body: {
        challengeId: pkRegOpts.data.challengeId,
        registrationJson: JSON.stringify({
          id: b64url(credIdBytes),
          rawId: b64url(credIdBytes),
          type: 'public-key',
          response: {
            clientDataJSON: b64url(clientDataReg),
            attestationObject: b64url(attObj),
          },
        }),
      },
    });
    assert.equal(pkRegVerify.status, 201);
    assert.equal(pkRegVerify.data.registered, true);

    // Passkey login flow
    const pkLoginOpts = await api(baseUrl, '/auth/passkey/login/options', {
      method: 'POST',
      body: { usernameOrHandle: '@restore_hero' },
    });
    assert.equal(pkLoginOpts.status, 200);
    const loginChallenge = pkLoginOpts.data.options.challenge;

    const authDataLogin = Buffer.concat([
      rpHash,
      Buffer.from([0x01]), // UP
      Buffer.from([0, 0, 0, 5]), // signCount = 5
    ]);
    const clientDataLogin = Buffer.from(
      JSON.stringify({
        type: 'webauthn.get',
        challenge: loginChallenge,
        origin: `https://${rpId}`,
      }),
    );
    const clientHash = crypto.createHash('sha256').update(clientDataLogin).digest();
    const signature = crypto.sign(
      'sha256',
      Buffer.concat([authDataLogin, clientHash]),
      ecPair.privateKey,
    );

    const pkLoginVerify = await api(baseUrl, '/auth/passkey/login/verify', {
      method: 'POST',
      body: {
        challengeId: pkLoginOpts.data.challengeId,
        assertionJson: JSON.stringify({
          id: b64url(credIdBytes),
          rawId: b64url(credIdBytes),
          type: 'public-key',
          response: {
            clientDataJSON: b64url(clientDataLogin),
            authenticatorData: b64url(authDataLogin),
            signature: b64url(signature),
          },
        }),
        deviceName: 'Restored via Passkey',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(pkLoginVerify.status, 200);
    assert.equal(pkLoginVerify.data.user.userId, origUserId);
    assert.equal(pkLoginVerify.data.device.name, 'Restored via Passkey');
    assert.ok(pkLoginVerify.data.token);
  } finally {
    await backend.close();
  }
});

test('FCM High-Priority Data Push wakes offline receiver and flushes queued offer on WS connect', async () => {
  const sentPushes = [];
  const backend = await createTrustDropBackend({
    sqlitePath: ':memory:',
    disableRateLimit: true,
    fcmSender: async (msg) => {
      sentPushes.push(msg);
      return { sent: true };
    },
  });
  const port = await backend.listen(0);
  const baseUrl = `http://127.0.0.1:${port}/api/v1`;

  try {
    // Health endpoint reports fcmConfigured: true
    const health = await api(baseUrl, '/health');
    assert.equal(health.data.fcmConfigured, true);

    const alice = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: { username: 'alice_fcm', displayName: 'Alice', deviceName: 'Alice Phone', deviceType: 'PHONE', publicKey: genEdKey() },
    });
    const bob = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: { username: 'bob_fcm', displayName: 'Bob', deviceName: 'Bob Closed App', deviceType: 'PHONE', publicKey: genEdKey() },
    });

    // Make Alice & Bob mutually accepted contacts
    const reqRes = await api(baseUrl, '/contacts/request', {
      method: 'POST',
      token: alice.data.token,
      body: { query: '@bob_fcm' },
    });
    assert.equal(reqRes.status, 201);
    const bobContacts = await api(baseUrl, '/contacts', { token: bob.data.token });
    const reqId = bobContacts.data.contacts[0].contactId;
    await api(baseUrl, `/contacts/${reqId}/accept`, { method: 'POST', token: bob.data.token });

    // Bob registers his device FCM push token, then stays offline (no open WebSocket)
    const pushReg = await api(baseUrl, '/devices/push-token', {
      method: 'POST',
      token: bob.data.token,
      body: { fcmToken: 'fcm_test_token_bob_phone_1234567890' },
    });
    assert.equal(pushReg.status, 200);
    assert.equal(pushReg.data.fcmConfigured, true);

    // Alice connects WS and sends transfer:offer while Bob has no active WS
    const aliceWs = new WebSocket(`ws://127.0.0.1:${port}/ws`, {
      headers: { Authorization: `Bearer ${alice.data.token}` },
    });
    const aliceFrames = [];
    await new Promise((resolve) => {
      aliceWs.on('message', (raw) => {
        const msg = JSON.parse(raw.toString());
        aliceFrames.push(msg);
        if (msg.type === 'session:ready') resolve();
      });
    });

    aliceWs.send(
      JSON.stringify({
        type: 'transfer:offer',
        targetDeviceId: bob.data.device.deviceId,
        transferId: 'tx_fcm_wake_1',
        payload: {
          fileName: 'vacation.mp4',
          fileSizeBytes: 4096,
          sha256Expected: 'sha256:abcdef0123456789',
          transferPath: 'LAN_DIRECT',
        },
      }),
    );

    // Alice receives transfer:push-waking instead of peer:offline
    const wakingFrame = await new Promise((resolve) => {
      const check = () => {
        const found = aliceFrames.find((f) => f.type === 'transfer:push-waking');
        if (found) return resolve(found);
        setTimeout(check, 20);
      };
      check();
    });
    assert.equal(wakingFrame.transferId, 'tx_fcm_wake_1');
    assert.equal(sentPushes.length, 1);
    assert.equal(sentPushes[0].token, 'fcm_test_token_bob_phone_1234567890');
    assert.equal(sentPushes[0].data.fileName, 'vacation.mp4');

    // Bob wakes via FCM and connects WS -> queued offer arrives immediately
    const bobWs = new WebSocket(`ws://127.0.0.1:${port}/ws`, {
      headers: { Authorization: `Bearer ${bob.data.token}` },
    });
    const receivedOffer = await new Promise((resolve, reject) => {
      const timer = setTimeout(() => reject(new Error('Timed out waiting for queued offer')), 3000);
      bobWs.on('message', (raw) => {
        const msg = JSON.parse(raw.toString());
        if (msg.type === 'transfer:offer' && msg.transferId === 'tx_fcm_wake_1') {
          clearTimeout(timer);
          resolve(msg);
        }
      });
    });
    assert.equal(receivedOffer.payload.fileName, 'vacation.mp4');

    aliceWs.close();
    bobWs.close();
  } finally {
    await backend.close();
  }
});

test('Play Store Compliance: Legal HTML routes and Authenticated + Public Data Deletion requests', async () => {
  const backend = await createTrustDropBackend({
    sqlitePath: ':memory:',
    disableRateLimit: true,
  });
  const port = await backend.listen(0);
  const rootUrl = `http://127.0.0.1:${port}`;
  const baseUrl = `${rootUrl}/api/v1`;

  try {
    for (const p of ['/privacy', '/terms', '/delete-account']) {
      const r = await fetch(`${rootUrl}${p}`);
      assert.equal(r.status, 200);
      assert.ok((await r.text()).includes('TrustDrop'));
    }

    const reg = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: {
        username: 'delete_me_user',
        displayName: 'Delete User',
        deviceName: 'Pixel Delete',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(reg.status, 201);

    // Log a history item then wipe HISTORY_ONLY
    const histAdd = await api(baseUrl, '/transfers/history', {
      method: 'POST',
      token: reg.data.token,
      body: {
        transferId: 'tx_del_hist_1',
        senderDeviceId: reg.data.device.deviceId,
        receiverDeviceId: reg.data.device.deviceId,
        fileName: 'temp.txt',
        fileSizeBytes: 128,
        sha256Hash: 'sha256:abcdef0123456789',
        transferPath: 'LAN_DIRECT',
        status: 'COMPLETED',
        sha256Verified: true,
      },
    });
    assert.equal(histAdd.status, 201);

    const histDel = await api(baseUrl, '/auth/delete-request', {
      method: 'POST',
      token: reg.data.token,
      body: { scope: 'HISTORY_ONLY', reason: 'Privacy' },
    });
    assert.equal(histDel.status, 200);
    assert.equal(histDel.data.accountDeleted, false);
    assert.ok(histDel.data.deletedHistoryCount >= 1);

    // FULL_ACCOUNT requires matching confirmUsername
    const badFullDel = await api(baseUrl, '/auth/delete-request', {
      method: 'POST',
      token: reg.data.token,
      body: { scope: 'FULL_ACCOUNT', confirmUsername: '@wrong_name' },
    });
    assert.equal(badFullDel.status, 400);

    // Confirm FULL_ACCOUNT via public web deletion endpoint using recoveryKey
    const badPubDel = await api(baseUrl, '/public/delete-request', {
      method: 'POST',
      body: {
        usernameOrHandle: '@delete_me_user',
        recoveryKey: 'TD-REC-0000-0000-0000-0000-0000-0000',
        scope: 'FULL_ACCOUNT',
      },
    });
    assert.equal(badPubDel.status, 401);

    const goodPubDel = await api(baseUrl, '/public/delete-request', {
      method: 'POST',
      body: {
        usernameOrHandle: '@delete_me_user',
        recoveryKey: reg.data.recoveryKey,
        scope: 'FULL_ACCOUNT',
      },
    });
    assert.equal(goodPubDel.status, 200);
    assert.equal(goodPubDel.data.accountDeleted, false);
    assert.equal(goodPubDel.data.scheduledForPermanentDeletion, true);
    assert.equal(goodPubDel.data.gracePeriodDays, 30);
    assert.ok(goodPubDel.data.deletionScheduledFor);

    // Refresh token issued prior to deletion request is revoked so silent refresh cannot bypass login check
    const staleRefresh = await api(baseUrl, '/auth/refresh', {
      method: 'POST',
      body: { refreshToken: reg.data.refreshToken },
    });
    assert.equal(staleRefresh.status, 401);

    // Returning within 30 days and logging in cancels scheduled deletion and preserves data
    const returnLogin = await api(baseUrl, '/auth/recover', {
      method: 'POST',
      body: {
        usernameOrHandle: '@delete_me_user',
        recoveryKey: reg.data.recoveryKey,
        deviceName: 'Returning Phone',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(returnLogin.status, 200);
    assert.equal(returnLogin.data.deletionCancelledOnLogin, true);
    assert.ok(returnLogin.data.previousDeletionScheduledFor);

    const meRestored = await api(baseUrl, '/auth/me', { token: returnLogin.data.token });
    assert.equal(meRestored.status, 200);
    assert.equal(meRestored.data.user.username, '@delete_me_user');

    // Now schedule full deletion again via authenticated endpoint and simulate >30 days elapsed
    const schedAgain = await api(baseUrl, '/auth/delete-request', {
      method: 'POST',
      token: returnLogin.data.token,
      body: { scope: 'FULL_ACCOUNT', confirmUsername: '@delete_me_user' },
    });
    assert.equal(schedAgain.status, 200);
    assert.equal(schedAgain.data.scheduledForPermanentDeletion, true);

    const pastIso = new Date(Date.now() - 60_000).toISOString();
    await backend.db.run(
      'UPDATE users SET deletion_scheduled_for = $1 WHERE user_id = $2',
      [pastIso, reg.data.user.userId],
    );
    await backend.db.cleanupExpired();

    const userRowAfterExpiry = await backend.db.get(
      'SELECT user_id FROM users WHERE user_id = $1',
      [reg.data.user.userId],
    );
    assert.equal(userRowAfterExpiry, null);
  } finally {
    await backend.close();
  }
});

test('Sign in with Google creates unified account, recovers on 2nd phone, links, cancels 30-day deletion, and purges Firebase UID', async () => {
  const deletedFirebaseUids = [];
  const backend = await createTrustDropBackend({
    sqlitePath: ':memory:',
    disableRateLimit: true,
    googleTokenVerifier: async (idToken) => {
      if (idToken === 'tok_google_user_one') {
        return {
          googleSub: 'gsub_111',
          firebaseUid: 'fb_uid_111',
          email: 'Goutham@Gmail.com',
          name: 'Goutham Google',
        };
      }
      if (idToken === 'tok_google_user_two') {
        return {
          googleSub: 'gsub_222',
          firebaseUid: 'fb_uid_222',
          email: 'friend@gmail.com',
          name: 'Friend User',
        };
      }
      throw new Error('Invalid Google ID token');
    },
    firebaseAuthDeleter: async (uid) => {
      deletedFirebaseUids.push(uid);
      return { deleted: true };
    },
  });
  const port = await backend.listen(0);
  const baseUrl = `http://127.0.0.1:${port}/api/v1`;

  try {
    // 1. First Phone signs in with Google -> creates unified account
    const g1 = await api(baseUrl, '/auth/google', {
      method: 'POST',
      body: {
        idToken: 'tok_google_user_one',
        deviceName: 'OnePlus Phone 1',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(g1.status, 201);
    assert.equal(g1.data.isNewAccount, true);
    assert.equal(g1.data.googleEmail, 'goutham@gmail.com');
    assert.ok(g1.data.recoveryKey.startsWith('TD-REC-'));

    const status1 = await api(baseUrl, '/auth/recovery-status', { token: g1.data.token });
    assert.equal(status1.status, 200);
    assert.equal(status1.data.googleEmail, 'goutham@gmail.com');

    // 2. Second Phone / Reinstall signs in with same Gmail -> recovers exact same account
    const g2 = await api(baseUrl, '/auth/google', {
      method: 'POST',
      body: {
        idToken: 'tok_google_user_one',
        deviceName: 'Pixel Phone 2',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(g2.status, 200);
    assert.equal(g2.data.isNewAccount, false);
    assert.equal(g2.data.user.userId, g1.data.user.userId);
    assert.equal(g2.data.user.username, g1.data.user.username);

    const devs = await api(baseUrl, '/devices', { token: g2.data.token });
    assert.equal(devs.status, 200);
    assert.equal(devs.data.devices.length, 2);

    // 3. Existing normal user links a second Google email; linking goutham@gmail.com clashes 409
    const manualUser = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: {
        username: '@manual_linker',
        displayName: 'Manual Linker',
        deviceName: 'Manual Phone',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(manualUser.status, 201);
    const clash = await api(baseUrl, '/auth/google/link', {
      method: 'POST',
      token: manualUser.data.token,
      body: { idToken: 'tok_google_user_one' },
    });
    assert.equal(clash.status, 409);
    const linked = await api(baseUrl, '/auth/google/link', {
      method: 'POST',
      token: manualUser.data.token,
      body: { idToken: 'tok_google_user_two' },
    });
    assert.equal(linked.status, 200);
    assert.equal(linked.data.googleEmail, 'friend@gmail.com');

    // 4. Schedule 30-day deletion on g1 -> return login with Google cancels deletion -> expired purge deletes Firebase UID
    const delReq = await api(baseUrl, '/auth/delete-request', {
      method: 'POST',
      token: g2.data.token,
      body: { scope: 'FULL_ACCOUNT', confirmUsername: g1.data.user.username },
    });
    assert.equal(delReq.status, 200);
    assert.equal(delReq.data.scheduledForPermanentDeletion, true);

    const returnGoogle = await api(baseUrl, '/auth/google', {
      method: 'POST',
      body: {
        idToken: 'tok_google_user_one',
        deviceName: 'Returned Phone 3',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(returnGoogle.status, 200);
    assert.equal(returnGoogle.data.deletionCancelledOnLogin, true);
    assert.equal(deletedFirebaseUids.length, 0);

    // Schedule again & expire > 30 days -> permanent purge removes both TrustDrop user & Firebase UID
    const delReq2 = await api(baseUrl, '/auth/delete-request', {
      method: 'POST',
      token: returnGoogle.data.token,
      body: { scope: 'FULL_ACCOUNT', confirmUsername: g1.data.user.username },
    });
    assert.equal(delReq2.status, 200);
    const pastIso = new Date(Date.now() - 60_000).toISOString();
    await backend.db.run(
      'UPDATE users SET deletion_scheduled_for = $1 WHERE user_id = $2',
      [pastIso, g1.data.user.userId],
    );
    const purgedCount = await purgeExpiredScheduledDeletions(backend.db, backend.hub, backend.fcm);
    assert.equal(purgedCount, 1);
    assert.deepEqual(deletedFirebaseUids, ['fb_uid_111']);
  } finally {
    await backend.close();
  }
});

test('Skipped Google Sign-In maps/merges temporary account data into existing Google account from Profile', async () => {
  const tokenMap = new Map([
    ['tok_prev_google', { googleSub: 'sub_prev_999', firebaseUid: 'fb_prev_999', email: 'prev@gmail.com', name: 'Prev User' }],
  ]);

  const backend = await createTrustDropBackend({
    nodeEnv: 'test',
    databaseUrl: '',
    sqlitePath: ':memory:',
    disableRateLimit: true,
    googleTokenVerifier: async (tok) => {
      const hit = tokenMap.get(tok);
      if (!hit) throw new Error('bad test google token');
      return hit;
    },
  });

  const port = await backend.listen(0);
  const baseUrl = `http://127.0.0.1:${port}/api/v1`;

  try {
    // 1. Existing Google account from before uninstall, plus a friend contact + transfer history
    const gPrev = await api(baseUrl, '/auth/google', {
      method: 'POST',
      body: {
        idToken: 'tok_prev_google',
        deviceName: 'Old Phone',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(gPrev.status, 201);

    const peer1 = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: {
        username: '@old_friend',
        displayName: 'Old Friend',
        deviceName: 'Peer1 Phone',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    const peer2 = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: {
        username: '@new_friend',
        displayName: 'New Friend',
        deviceName: 'Peer2 Phone',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });

    // Previous Google account adds @old_friend
    const reqOld = await api(baseUrl, '/contacts/request', {
      method: 'POST',
      token: gPrev.data.token,
      body: { query: '@old_friend' },
    });
    assert.equal(reqOld.status, 201);
    const p1Incoming = await api(baseUrl, '/contacts', { token: peer1.data.token });
    const p1ReqId = p1Incoming.data.contacts.find((c) => c.status === 'PENDING_INCOMING').contactId;
    await api(baseUrl, `/contacts/${p1ReqId}/accept`, {
      method: 'POST',
      token: peer1.data.token,
    });

    // 2. User skips Google during onboarding on reinstalled phone, registers manually & adds @new_friend + group + history
    const skippedUser = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: {
        username: '@skipped_temp',
        displayName: 'Temp Name',
        deviceName: 'New Reinstalled Phone',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(skippedUser.status, 201);

    const reqNew = await api(baseUrl, '/contacts/request', {
      method: 'POST',
      token: skippedUser.data.token,
      body: { query: '@new_friend' },
    });
    assert.equal(reqNew.status, 201);
    const p2Incoming = await api(baseUrl, '/contacts', { token: peer2.data.token });
    const p2ReqId = p2Incoming.data.contacts.find((c) => c.status === 'PENDING_INCOMING').contactId;
    await api(baseUrl, `/contacts/${p2ReqId}/accept`, {
      method: 'POST',
      token: peer2.data.token,
    });

    const grp = await api(baseUrl, '/groups', {
      method: 'POST',
      token: skippedUser.data.token,
      body: { name: 'Merged Group', memberUserIds: [peer2.data.user.userId] },
    });
    assert.equal(grp.status, 201);

    const hist = await api(baseUrl, '/transfers/history', {
      method: 'POST',
      token: skippedUser.data.token,
      body: {
        transferId: 'tx_merge_test_1',
        senderDeviceId: skippedUser.data.device.deviceId,
        receiverDeviceId: peer2.data.device.deviceId,
        fileName: 'receipt.pdf',
        fileSizeBytes: 4096,
        sha256Hash: 'sha256:' + 'b'.repeat(64),
        transferPath: 'LAN_DIRECT',
        status: 'COMPLETED',
        sha256Verified: true,
      },
    });
    assert.equal(hist.status, 201);

    // 3. In Profile, user taps Sign in with Google (mergeExisting: true) -> maps both datasets together cleanly
    const mergeRes = await api(baseUrl, '/auth/google/link', {
      method: 'POST',
      token: skippedUser.data.token,
      body: { idToken: 'tok_prev_google', mergeExisting: true },
    });
    assert.equal(mergeRes.status, 200);
    assert.equal(mergeRes.data.linked, true);
    assert.equal(mergeRes.data.merged, true);
    assert.equal(mergeRes.data.googleEmail, 'prev@gmail.com');
    assert.equal(mergeRes.data.user.userId, gPrev.data.user.userId);
    assert.ok(mergeRes.data.token);

    // Verify merged account now has BOTH phones, BOTH friends, the group, and transfer history!
    const mergedContacts = await api(baseUrl, '/contacts', { token: mergeRes.data.token });
    assert.equal(mergedContacts.status, 200);
    const handles = mergedContacts.data.contacts.map((c) => c.username).sort();
    assert.deepEqual(handles, ['@new_friend', '@old_friend']);

    const mergedDevices = await api(baseUrl, '/devices', { token: mergeRes.data.token });
    assert.equal(mergedDevices.status, 200);
    assert.equal(mergedDevices.data.devices.length, 2);

    const mergedGroups = await api(baseUrl, '/groups', { token: mergeRes.data.token });
    assert.equal(mergedGroups.status, 200);
    assert.ok(mergedGroups.data.groups.some((g) => g.name === 'Merged Group'));

    const mergedHist = await api(baseUrl, '/transfers/history', { token: mergeRes.data.token });
    assert.equal(mergedHist.status, 200);
    assert.ok(mergedHist.data.history.some((t) => t.transferId === 'tx_merge_test_1'));

    // Temporary account token is now invalid (temp user merged & deleted)
    const staleMe = await api(baseUrl, '/auth/me', { token: skippedUser.data.token });
    assert.equal(staleMe.status, 401);
  } finally {
    await backend.close();
  }
});

test('Multi-device Google link and merge notifies and migrates all other connected devices cleanly', async () => {
  const tokenMap = new Map([
    ['tok_existing_multi', { googleSub: 'sub_multi_1', firebaseUid: 'fb_multi_1', email: 'multi@gmail.com', name: 'Multi User' }],
    ['tok_fresh_multi', { googleSub: 'sub_fresh_2', firebaseUid: 'fb_fresh_2', email: 'freshmulti@gmail.com', name: 'Fresh Multi' }],
  ]);

  const backend = await createTrustDropBackend({
    nodeEnv: 'test',
    databaseUrl: '',
    sqlitePath: ':memory:',
    disableRateLimit: true,
    googleTokenVerifier: async (tok) => {
      const hit = tokenMap.get(tok);
      if (!hit) throw new Error('bad test google token');
      return hit;
    },
  });

  const port = await backend.listen(0);
  const baseUrl = `http://127.0.0.1:${port}/api/v1`;
  const wsUrl = `ws://127.0.0.1:${port}/ws`;

  try {
    // 1. Existing Google account (@multi_owner) with 1 initial phone
    const gExisting = await api(baseUrl, '/auth/google', {
      method: 'POST',
      body: {
        idToken: 'tok_existing_multi',
        deviceName: 'Primary Google Phone',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(gExisting.status, 201);

    // 2. User skips Google on Phone A (@temp_multi) and pairs/adds Phone B + TV on that temporary account
    const tempPhoneA = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: {
        username: '@temp_multi',
        displayName: 'Temp Multi',
        deviceName: 'Temp Phone A',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(tempPhoneA.status, 201);

    const tempPhoneB = await api(baseUrl, '/devices', {
      method: 'POST',
      token: tempPhoneA.data.token,
      body: {
        deviceName: 'Temp Phone B',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(tempPhoneB.status, 201);

    // Connect Phone B's WebSocket on the temporary account
    const phoneBEvents = [];
    let phoneBCloseCode = null;
    await new Promise((resolve, reject) => {
      const ws = new WebSocket(wsUrl, {
        headers: { Authorization: `Bearer ${tempPhoneB.data.token}` },
      });
      const timer = setTimeout(() => reject(new Error('Phone B WS ready timeout')), 5000);
      ws.on('message', (buf) => {
        const msg = JSON.parse(buf.toString());
        phoneBEvents.push(msg);
        if (msg.type === 'session:ready') {
          clearTimeout(timer);
          resolve();
        }
      });
      ws.on('close', (code) => {
        phoneBCloseCode = code;
      });
      ws.on('error', reject);
    });

    // 3. Phone A links existing Google account (`mergeExisting: true`)
    const mergeRes = await api(baseUrl, '/auth/google/link', {
      method: 'POST',
      token: tempPhoneA.data.token,
      body: { idToken: 'tok_existing_multi', mergeExisting: true },
    });
    assert.equal(mergeRes.status, 200);
    assert.equal(mergeRes.data.merged, true);

    // Wait briefly for close frame delivery to Phone B
    await new Promise((r) => setTimeout(r, 80));
    const migratedFrame = phoneBEvents.find((e) => e.type === 'session:migrated');
    const revokedFrame = phoneBEvents.find((e) => e.type === 'session:revoked');
    assert.ok(migratedFrame, 'Phone B should receive session:migrated');
    assert.equal(revokedFrame, undefined, 'Phone B must NOT receive session:revoked');
    assert.equal(migratedFrame.targetUserId, gExisting.data.user.userId);
    assert.equal(migratedFrame.googleEmail, 'multi@gmail.com');
    assert.equal(phoneBCloseCode, 4002);

    // Phone B refreshes with its existing refresh token -> seamlessly gets migrated into gExisting!
    const phoneBRefresh = await api(baseUrl, '/auth/refresh', {
      method: 'POST',
      body: { refreshToken: tempPhoneB.data.refreshToken },
    });
    assert.equal(phoneBRefresh.status, 200);

    const phoneBMe = await api(baseUrl, '/auth/me', { token: phoneBRefresh.data.token });
    assert.equal(phoneBMe.status, 200);
    assert.equal(phoneBMe.data.user.userId, gExisting.data.user.userId);
    assert.equal(phoneBMe.data.devices.length, 3);

    const phoneBRecovery = await api(baseUrl, '/auth/recovery-status', { token: phoneBRefresh.data.token });
    assert.equal(phoneBRecovery.status, 200);
    assert.equal(phoneBRecovery.data.googleEmail, 'multi@gmail.com');

    // 4. Fresh-Gmail link on a multi-device account broadcasts live profile:updated to Phone 2
    const freshA = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: {
        username: '@fresh_multi_a',
        displayName: 'Fresh A',
        deviceName: 'Fresh Phone A',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    const freshB = await api(baseUrl, '/devices', {
      method: 'POST',
      token: freshA.data.token,
      body: {
        deviceName: 'Fresh Phone B',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    const freshBEvents = [];
    const freshWs = await new Promise((resolve, reject) => {
      const ws = new WebSocket(wsUrl, {
        headers: { Authorization: `Bearer ${freshB.data.token}` },
      });
      ws.on('message', (buf) => {
        const msg = JSON.parse(buf.toString());
        freshBEvents.push(msg);
        if (msg.type === 'session:ready') resolve(ws);
      });
      ws.on('error', reject);
    });

    const freshLink = await api(baseUrl, '/auth/google/link', {
      method: 'POST',
      token: freshA.data.token,
      body: { idToken: 'tok_fresh_multi', mergeExisting: true },
    });
    assert.equal(freshLink.status, 200);
    assert.equal(freshLink.data.merged, false);

    await new Promise((r) => setTimeout(r, 80));
    freshWs.close();
    const profUpd = freshBEvents.find((e) => e.type === 'profile:updated');
    assert.ok(profUpd, 'Phone B should receive profile:updated broadcast');
    assert.equal(profUpd.googleEmail, 'freshmulti@gmail.com');

    const freshBRec = await api(baseUrl, '/auth/recovery-status', { token: freshB.data.token });
    assert.equal(freshBRec.status, 200);
    assert.equal(freshBRec.data.googleEmail, 'freshmulti@gmail.com');
  } finally {
    await backend.close();
  }
});

function signTestRs256Jwt({ kid, privateKey, claims }) {
  const headerB64 = b64url(JSON.stringify({ alg: 'RS256', typ: 'JWT', kid }));
  const payloadB64 = b64url(JSON.stringify(claims));
  const unsigned = `${headerB64}.${payloadB64}`;
  const sig = crypto.sign('RSA-SHA256', Buffer.from(unsigned), privateKey);
  return `${unsigned}.${b64url(sig)}`;
}

test('verifyGoogleOrFirebaseToken validates RS256 Firebase & Google tokens, handles JWKS key rotation, and enforces claims', async () => {
  clearGoogleJwksCache();
  const key1 = crypto.generateKeyPairSync('rsa', { modulusLength: 2048 });
  const key2 = crypto.generateKeyPairSync('rsa', { modulusLength: 2048 });
  const jwk1 = { ...key1.publicKey.export({ format: 'jwk' }), kid: 'kid-1', use: 'sig', alg: 'RS256' };
  const jwk2 = { ...key2.publicKey.export({ format: 'jwk' }), kid: 'kid-2', use: 'sig', alg: 'RS256' };

  let activeKeys = [jwk1];
  let fetchCalls = 0;
  const mockFetch = async () => {
    fetchCalls += 1;
    return {
      ok: true,
      status: 200,
      headers: { get: () => 'public, max-age=3600' },
      json: async () => ({ keys: activeKeys }),
    };
  };

  const now = Math.floor(Date.now() / 1000);

  // 1. Firebase ID token (Android, Web, Desktop bridge) for trustdrop-app-1116
  const fbJwt = signTestRs256Jwt({
    kid: 'kid-1',
    privateKey: key1.privateKey,
    claims: {
      iss: 'https://securetoken.google.com/trustdrop-app-1116',
      aud: 'trustdrop-app-1116',
      sub: 'fb_user_abc',
      user_id: 'fb_user_abc',
      email: 'Goutham.Test@gmail.com',
      email_verified: true,
      name: 'Goutham Reddy',
      firebase: { identities: { 'google.com': ['10999888777'] } },
      iat: now,
      exp: now + 3600,
    },
  });
  const fbParsed = await verifyGoogleOrFirebaseToken(fbJwt, { jwksFetch: mockFetch });
  assert.equal(fbParsed.firebaseUid, 'fb_user_abc');
  assert.equal(fbParsed.googleSub, '10999888777');
  assert.equal(fbParsed.email, 'goutham.test@gmail.com');
  assert.equal(fbParsed.name, 'Goutham Reddy');
  assert.equal(fetchCalls, 1);

  // 2. JWKS rotation: server encounters unseen kid-2 while cache is still warm -> refreshes JWKS automatically
  activeKeys = [jwk1, jwk2];
  const rotatedFbJwt = signTestRs256Jwt({
    kid: 'kid-2',
    privateKey: key2.privateKey,
    claims: {
      iss: 'https://securetoken.google.com/trustdrop-app-1116',
      aud: 'trustdrop-app-1116',
      sub: 'fb_user_rot',
      email: 'rotated@gmail.com',
      email_verified: true,
      iat: now,
      exp: now + 3600,
    },
  });
  const rotParsed = await verifyGoogleOrFirebaseToken(rotatedFbJwt, { jwksFetch: mockFetch });
  assert.equal(rotParsed.email, 'rotated@gmail.com');
  assert.equal(fetchCalls, 2);

  // 3. Direct Google OAuth ID token (Web client ID aud or Android client azp)
  const googleJwt = signTestRs256Jwt({
    kid: 'kid-2',
    privateKey: key2.privateKey,
    claims: {
      iss: 'https://accounts.google.com',
      aud: '836533628567-eisge12pbv1rvpr1nkk2okbg4a702g6r.apps.googleusercontent.com',
      azp: '836533628567-3ij7l77s3r786ggtg7jq2qt8778ocjln.apps.googleusercontent.com',
      sub: 'google_sub_direct',
      email: 'direct@gmail.com',
      email_verified: true,
      iat: now,
      exp: now + 3600,
    },
  });
  const googleParsed = await verifyGoogleOrFirebaseToken(googleJwt, { jwksFetch: mockFetch });
  assert.equal(googleParsed.googleSub, 'google_sub_direct');
  assert.equal(googleParsed.firebaseUid, null);
  assert.equal(googleParsed.email, 'direct@gmail.com');

  // 4. Reject unverified email and untrusted audience
  const unverifiedJwt = signTestRs256Jwt({
    kid: 'kid-2',
    privateKey: key2.privateKey,
    claims: {
      iss: 'https://securetoken.google.com/trustdrop-app-1116',
      aud: 'trustdrop-app-1116',
      sub: 'fb_unverified',
      email: 'nope@gmail.com',
      email_verified: 'false',
      iat: now,
      exp: now + 3600,
    },
  });
  await assert.rejects(() => verifyGoogleOrFirebaseToken(unverifiedJwt, { jwksFetch: mockFetch }), /Verified Google email/);

  const badAudJwt = signTestRs256Jwt({
    kid: 'kid-2',
    privateKey: key2.privateKey,
    claims: {
      iss: 'https://accounts.google.com',
      aud: '999999999999-otherapp.apps.googleusercontent.com',
      sub: 'sub_other',
      email: 'other@gmail.com',
      email_verified: true,
      iat: now,
      exp: now + 3600,
    },
  });
  await assert.rejects(() => verifyGoogleOrFirebaseToken(badAudJwt, { jwksFetch: mockFetch }), /audience mismatch/);
});

test('Google Sign-In works across PHONE, WEB, and DESKTOP (incl. 32-byte raw Desktop keys & production CORS)', async () => {
  const backend = await createTrustDropBackend({
    nodeEnv: 'production',
    tokenSecret: 'test-prod-secret-at-least-32-chars-long',
    sqlitePath: ':memory:',
    disableRateLimit: true,
    googleTokenVerifier: async () => ({
      googleSub: 'sub_cross_platform',
      firebaseUid: 'fb_cross_platform',
      email: 'cross@gmail.com',
      name: 'Cross Platform User',
    }),
  });
  const port = await backend.listen(0);
  const baseUrl = `http://127.0.0.1:${port}/api/v1`;

  try {
    // 1. Production CORS allows Web hosting origins & blocks untrusted origin
    for (const allowedOrigin of [
      'https://trustdrop-app-1116.web.app',
      'https://trustdrop-app-1116.firebaseapp.com',
      'https://trustdrop-web.vercel.app',
      'https://trustdrop-web-preview123.vercel.app',
    ]) {
      const preflight = await fetch(`${baseUrl}/auth/google`, {
        method: 'OPTIONS',
        headers: {
          Origin: allowedOrigin,
          'Access-Control-Request-Method': 'POST',
          'Access-Control-Request-Headers': 'Content-Type, Authorization',
        },
      });
      assert.equal(preflight.headers.get('access-control-allow-origin'), allowedOrigin);
    }

    const blockedPreflight = await fetch(`${baseUrl}/auth/google`, {
      method: 'OPTIONS',
      headers: {
        Origin: 'https://evil.example.com',
        'Access-Control-Request-Method': 'POST',
      },
    });
    assert.equal(blockedPreflight.headers.get('access-control-allow-origin'), null);

    // 2. WEB client signs in with long/null fields normalized cleanly
    const webRes = await api(baseUrl, '/auth/google', {
      method: 'POST',
      body: {
        idToken: 'tok_web_google',
        deviceName: '   ',
        deviceType: 'WEB',
        publicKey: genEdKey(),
        preferredUsername: null,
        displayName: 'A'.repeat(120),
      },
    });
    assert.equal(webRes.status, 201);
    assert.equal(webRes.data.device.type, 'WEB');
    assert.equal(webRes.data.device.name, 'Web Browser');
    assert.equal(webRes.data.user.displayName.length, 60);

    // 3. DESKTOP client (raw 32-byte Ed25519 key) signs in to same Google account & completes challenge-verify
    const deskPair = crypto.generateKeyPairSync('ed25519');
    const spkiDer = deskPair.publicKey.export({ type: 'spki', format: 'der' });
    const raw32B64 = spkiDer.subarray(spkiDer.length - 32).toString('base64');

    const deskRes = await api(baseUrl, '/auth/google', {
      method: 'POST',
      body: {
        idToken: 'tok_desktop_google',
        deviceName: 'Windows Workstation',
        deviceType: 'DESKTOP',
        publicKey: raw32B64,
      },
    });
    assert.equal(deskRes.status, 200);
    assert.equal(deskRes.data.user.userId, webRes.data.user.userId);
    assert.equal(deskRes.data.device.type, 'DESKTOP');

    const chal = await api(baseUrl, '/auth/challenge', {
      method: 'POST',
      body: { deviceId: deskRes.data.device.deviceId },
    });
    assert.equal(chal.status, 200);
    const sigB64 = crypto.sign(null, Buffer.from(chal.data.nonce, 'utf8'), deskPair.privateKey).toString('base64');
    assert.equal(verifyDeviceSignature(raw32B64, chal.data.nonce, sigB64), true);

    const ver = await api(baseUrl, '/auth/verify', {
      method: 'POST',
      body: { challengeId: chal.data.challengeId, signature: sigB64 },
    });
    assert.equal(ver.status, 200);
    assert.ok(ver.data.token);

    // 4. PHONE client joins same account
    const phoneRes = await api(baseUrl, '/auth/google', {
      method: 'POST',
      body: {
        idToken: 'tok_phone_google',
        deviceName: 'Pixel 9',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(phoneRes.status, 200);
    assert.equal(phoneRes.data.user.userId, webRes.data.user.userId);

    const devs = await api(baseUrl, '/devices', { token: phoneRes.data.token });
    assert.equal(devs.status, 200);
    assert.deepEqual(
      devs.data.devices.map((d) => d.type).sort(),
      ['DESKTOP', 'PHONE', 'WEB'],
    );
  } finally {
    await backend.close();
  }
});

test('Regression: no untyped PostgreSQL $n IS (NOT) NULL parameters (42P08) and null firebaseUid works in Google Auth/Link', async () => {
  const testDir = path.dirname(fileURLToPath(import.meta.url));
  const srcDir = path.resolve(testDir, '../src');
  const walk = (dir) =>
    fs.readdirSync(dir, { withFileTypes: true }).flatMap((entry) => {
      const full = path.join(dir, entry.name);
      return entry.isDirectory() ? walk(full) : entry.name.endsWith('.js') ? [full] : [];
    });
  for (const file of walk(srcDir)) {
    const content = fs.readFileSync(file, 'utf8');
    assert.equal(
      /\$\d+\s+IS\s+(?:NOT\s+)?NULL/i.test(content),
      false,
      `Found untyped PostgreSQL "$n IS (NOT) NULL" in ${path.relative(srcDir, file)}`,
    );
  }

  let nextTokenIdx = 0;
  const backend = await createTrustDropBackend({
    sqlitePath: ':memory:',
    disableRateLimit: true,
    googleTokenVerifier: async (idToken) => {
      if (idToken === 'tok_no_fb_uid') {
        return { googleSub: 'gsub_no_fb', firebaseUid: null, email: 'nofb@gmail.com', name: 'No FB' };
      }
      if (idToken === 'tok_with_fb_uid') {
        return { googleSub: 'gsub_no_fb', firebaseUid: 'fb_added_later', email: 'nofb@gmail.com', name: 'With FB' };
      }
      nextTokenIdx += 1;
      return { googleSub: `gsub_${nextTokenIdx}`, firebaseUid: null, email: `u${nextTokenIdx}@gmail.com`, name: 'Other' };
    },
  });
  const port = await backend.listen(0);
  const baseUrl = `http://127.0.0.1:${port}/api/v1`;

  try {
    const first = await api(baseUrl, '/auth/google', {
      method: 'POST',
      body: { idToken: 'tok_no_fb_uid', deviceName: 'Phone 1', deviceType: 'PHONE', publicKey: genEdKey() },
    });
    assert.equal(first.status, 201);

    const second = await api(baseUrl, '/auth/google', {
      method: 'POST',
      body: { idToken: 'tok_with_fb_uid', deviceName: 'Web 1', deviceType: 'WEB', publicKey: genEdKey() },
    });
    assert.equal(second.status, 200);
    assert.equal(second.data.user.userId, first.data.user.userId);

    const temp = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: { username: '@pg_null_merge', displayName: 'Temp', deviceName: 'PC', deviceType: 'DESKTOP', publicKey: genEdKey() },
    });
    assert.equal(temp.status, 201);

    const merged = await api(baseUrl, '/auth/google/link', {
      method: 'POST',
      token: temp.data.token,
      body: { idToken: 'tok_no_fb_uid', mergeExisting: true },
    });
    assert.equal(merged.status, 200);
    assert.equal(merged.data.merged, true);
    assert.equal(merged.data.user.userId, first.data.user.userId);
  } finally {
    await backend.close();
  }
});

test('Regression: Restore Account Web device-link aliases, Passkey optionsJson/passkeyCount, malformed payloads return 4xx (not 500), and serverless PG pool cap', async () => {
  const prevVercel = process.env.VERCEL;
  const prevPoolMax = process.env.PG_POOL_MAX;
  try {
    delete process.env.PG_POOL_MAX;
    process.env.VERCEL = '1';
    assert.equal(loadConfig().pgPoolMax, 1);
    delete process.env.VERCEL;
    assert.equal(loadConfig().pgPoolMax, 4);
  } finally {
    if (prevVercel === undefined) delete process.env.VERCEL;
    else process.env.VERCEL = prevVercel;
    if (prevPoolMax === undefined) delete process.env.PG_POOL_MAX;
    else process.env.PG_POOL_MAX = prevPoolMax;
  }

  const backend = await createTrustDropBackend({
    sqlitePath: ':memory:',
    disableRateLimit: true,
  });
  const port = await backend.listen(0);
  const baseUrl = `http://127.0.0.1:${port}/api/v1`;

  try {
    const reg = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: {
        username: 'restore_web_compat',
        displayName: 'Restore Web',
        deviceName: 'Primary Device',
        deviceType: 'PHONE',
        publicKey: genEdKey(),
      },
    });
    assert.equal(reg.status, 201);

    // 1. Recovery Key with blank deviceName falls back cleanly to deviceType default
    const recBlankName = await api(baseUrl, '/auth/recover', {
      method: 'POST',
      body: {
        usernameOrHandle: '@restore_web_compat',
        recoveryKey: reg.data.recoveryKey,
        deviceName: '   ',
        deviceType: 'WEB',
        publicKey: genEdKey(),
      },
    });
    assert.equal(recBlankName.status, 200);
    assert.equal(recBlankName.data.device.name, 'Web Browser');

    // 2. Web /auth/device-link/* aliases work identically to /auth/link/*
    const dlStart = await api(baseUrl, '/auth/device-link/start', {
      method: 'POST',
      body: {
        deviceName: null,
        deviceType: 'DESKTOP',
        publicKey: genEdKey(),
      },
    });
    assert.equal(dlStart.status, 201);

    const dlApprove = await api(baseUrl, '/auth/device-link/approve', {
      method: 'POST',
      token: reg.data.token,
      body: { linkTokenOrCode: dlStart.data.qrPayload },
    });
    assert.equal(dlApprove.status, 200);
    assert.equal(dlApprove.data.approved, true);
    assert.equal(dlApprove.data.device.name, 'Desktop');

    const dlPoll = await api(
      baseUrl,
      `/auth/device-link/${dlStart.data.linkId}?linkToken=${encodeURIComponent(dlStart.data.linkToken)}`,
    );
    assert.equal(dlPoll.status, 200);
    assert.equal(dlPoll.data.status, 'APPROVED');
    assert.equal(dlPoll.data.user.userId, reg.data.user.userId);

    // 3. Passkey options expose both `options` (Android/Desktop) and `optionsJson` (Web)
    const pkRegOpts = await api(baseUrl, '/auth/passkey/register/options', {
      method: 'POST',
      token: reg.data.token,
    });
    assert.equal(pkRegOpts.status, 200);
    assert.deepEqual(pkRegOpts.data.optionsJson, pkRegOpts.data.options);

    // Malformed / unsupported registration returns 400 (never 500)
    const badRegJson = await api(baseUrl, '/auth/passkey/register/verify', {
      method: 'POST',
      token: reg.data.token,
      body: {
        challengeId: pkRegOpts.data.challengeId,
        registrationJson: '{not-valid-json',
      },
    });
    assert.equal(badRegJson.status, 400);

    // Ed25519 WebAuthn passkey registration + login returns passkeyCount and verifies cleanly
    const rpId = pkRegOpts.data.options.rp.id;
    const regChallenge = pkRegOpts.data.options.challenge;
    const edPair = crypto.generateKeyPairSync('ed25519');
    const edSpki = edPair.publicKey.export({ type: 'spki', format: 'der' });
    const edRawX = edSpki.subarray(edSpki.length - 32);
    const coseEd = encodeCborSimple(
      new Map([
        [1, 1],
        [3, -8],
        [-1, 6],
        [-2, edRawX],
      ]),
    );
    const credIdBytes = crypto.randomBytes(24);
    const rpHash = crypto.createHash('sha256').update(rpId).digest();
    const credLenBuf = Buffer.alloc(2);
    credLenBuf.writeUInt16BE(credIdBytes.length, 0);
    const authDataReg = Buffer.concat([
      rpHash,
      Buffer.from([0x41]),
      Buffer.alloc(4),
      Buffer.alloc(16),
      credLenBuf,
      credIdBytes,
      coseEd,
    ]);
    const attObj = encodeCborSimple(new Map([['fmt', 'none'], ['authData', authDataReg]]));
    const regClientData = b64url(Buffer.from(JSON.stringify({ type: 'webauthn.create', challenge: regChallenge })));
    const pkRegVer = await api(baseUrl, '/auth/passkey/register/verify', {
      method: 'POST',
      token: reg.data.token,
      body: {
        challengeId: pkRegOpts.data.challengeId,
        registrationJson: {
          id: b64url(credIdBytes),
          type: 'public-key',
          response: { clientDataJSON: regClientData, attestationObject: b64url(attObj) },
        },
      },
    });
    assert.equal(pkRegVer.status, 201);
    assert.equal(pkRegVer.data.registered, true);
    assert.equal(pkRegVer.data.passkeyCount, 1);

    const pkLoginOpts = await api(baseUrl, '/auth/passkey/login/options', {
      method: 'POST',
      body: { usernameOrHandle: '@restore_web_compat' },
    });
    assert.equal(pkLoginOpts.status, 200);
    assert.deepEqual(pkLoginOpts.data.optionsJson, pkLoginOpts.data.options);

    // Malformed assertionJson returns 400/401 instead of 500
    const badAssertJson = await api(baseUrl, '/auth/passkey/login/verify', {
      method: 'POST',
      body: {
        challengeId: pkLoginOpts.data.challengeId,
        assertionJson: '{malformed-json',
        deviceName: 'Web',
        deviceType: 'WEB',
        publicKey: genEdKey(),
      },
    });
    assert.equal(badAssertJson.status, 400);

    const badAssertFields = await api(baseUrl, '/auth/passkey/login/verify', {
      method: 'POST',
      body: {
        challengeId: pkLoginOpts.data.challengeId,
        assertionJson: { id: b64url(credIdBytes), response: { clientDataJSON: 'invalid' } },
        deviceName: 'Web',
        deviceType: 'WEB',
        publicKey: genEdKey(),
      },
    });
    assert.equal(badAssertFields.status, 401);

    // Valid Ed25519 assertion succeeds
    const authDataLogin = Buffer.concat([rpHash, Buffer.from([0x05]), Buffer.from([0, 0, 0, 1])]);
    const loginClientData = b64url(
      Buffer.from(JSON.stringify({ type: 'webauthn.get', challenge: pkLoginOpts.data.options.challenge })),
    );
    const clientDataHash = crypto.createHash('sha256').update(Buffer.from(loginClientData, 'base64url')).digest();
    const sig = crypto.sign(null, Buffer.concat([authDataLogin, clientDataHash]), edPair.privateKey);
    const pkLoginOk = await api(baseUrl, '/auth/passkey/login/verify', {
      method: 'POST',
      body: {
        challengeId: pkLoginOpts.data.challengeId,
        assertionJson: {
          id: b64url(credIdBytes),
          response: {
            clientDataJSON: loginClientData,
            authenticatorData: b64url(authDataLogin),
            signature: b64url(sig),
          },
        },
        deviceName: '   ',
        deviceType: 'DESKTOP',
        publicKey: genEdKey(),
      },
    });
    assert.equal(pkLoginOk.status, 200);
    assert.equal(pkLoginOk.data.user.userId, reg.data.user.userId);
    assert.equal(pkLoginOk.data.device.name, 'Desktop');
  } finally {
    await backend.close();
  }
});
