import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { WebSocket } from 'ws';
import { createTrustDropBackend } from '../src/app.js';

async function registerTestDevice(baseUrl, username) {
  const kp = crypto.generateKeyPairSync('ed25519');
  const publicKey = kp.publicKey.export({ type: 'spki', format: 'der' }).toString('base64');
  const res = await fetch(`${baseUrl}/auth/register`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      username,
      displayName: username,
      deviceName: 'TestDevice',
      deviceType: 'PHONE',
      publicKey,
    }),
  });
  const body = await res.json();
  assert.equal(res.status, 201, JSON.stringify(body));
  return body;
}

function openWs(wsUrl, token) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(`${wsUrl}?token=${encodeURIComponent(token)}`);
    const messages = [];
    ws.on('message', (raw) => {
      messages.push(JSON.parse(raw.toString('utf8')));
    });
    ws.once('open', () => resolve({ ws, messages }));
    ws.once('error', reject);
  });
}

async function waitForMsg(messages, pred, timeoutMs = 4000) {
  const deadline = Date.now() + timeoutMs;
  while (Date.now() < deadline) {
    const hit = messages.find(pred);
    if (hit) return hit;
    await new Promise((r) => setTimeout(r, 15));
  }
  throw new Error(`Timed out waiting for WS message; got: ${JSON.stringify(messages.map((m) => m.type))}`);
}

test('Croc-style roomPhrase quick-sessions, E2EE cipherB64 relay, and health relay stats', async () => {
  const backend = await createTrustDropBackend();
  const port = await backend.listen(0);
  const baseUrl = `http://127.0.0.1:${port}/api/v1`;
  const wsUrl = `ws://127.0.0.1:${port}/ws`;

  try {
    const suffix = Date.now().toString(36).slice(-5);
    const alice = await registerTestDevice(baseUrl, `@croc_a_${suffix}`);
    const bob = await registerTestDevice(baseUrl, `@croc_b_${suffix}`);

    // 1. Default receive quick-session returns roomPhrase alongside quickToken
    const recvRes = await fetch(`${baseUrl}/transfers/quick-session`, {
      method: 'POST',
      headers: { Authorization: `Bearer ${bob.token}` },
    });
    assert.equal(recvRes.status, 201);
    const recvSession = await recvRes.json();
    assert.match(recvSession.roomPhrase, /^\d{2}-[a-z]+-[a-z]+-[a-z]+$/);
    assert.equal(recvSession.role, 'receive');

    // 2. Quick-send session with fileSummary + case-insensitive lookup by roomPhrase
    const sendRes = await fetch(`${baseUrl}/transfers/quick-session`, {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        Authorization: `Bearer ${alice.token}`,
      },
      body: JSON.stringify({
        role: 'send',
        fileSummary: [{ name: 'demo.mp4', sizeBytes: 1048576 }],
      }),
    });
    assert.equal(sendRes.status, 201);
    const sendSession = await sendRes.json();
    assert.equal(sendSession.role, 'send');
    assert.equal(sendSession.fileSummary.length, 1);

    const lookupRes = await fetch(
      `${baseUrl}/transfers/quick-session/${encodeURIComponent(sendSession.roomPhrase.toUpperCase())}`,
      { headers: { Authorization: `Bearer ${bob.token}` } },
    );
    assert.equal(lookupRes.status, 200);
    const lookedUp = await lookupRes.json();
    assert.equal(lookedUp.quickToken, sendSession.quickToken);
    assert.equal(lookedUp.role, 'send');
    assert.equal(lookedUp.fileSummary[0].name, 'demo.mp4');

    // 3. E2EE transfer:key-exchange + cipherB64 chunk over /ws
    const sockA = await openWs(wsUrl, alice.token);
    const sockB = await openWs(wsUrl, bob.token);
    await waitForMsg(sockA.messages, (m) => m.type === 'session:ready');
    await waitForMsg(sockB.messages, (m) => m.type === 'session:ready');

    // 2b. Receiver can send quickPull transfer:p2p-endpoint to quick-send creator without contact pairing
    sockB.ws.send(
      JSON.stringify({
        type: 'transfer:p2p-endpoint',
        targetDeviceId: alice.device.deviceId,
        payload: { quickPull: true, quickToken: sendSession.quickToken },
      }),
    );
    const pullEvt = await waitForMsg(
      sockA.messages,
      (m) => m.type === 'transfer:p2p-endpoint' && m.payload?.quickPull === true,
    );
    assert.equal(pullEvt.payload.quickToken, sendSession.quickToken);

    const txId = 'tx_croc_e2ee_1';
    sockA.ws.send(
      JSON.stringify({
        type: 'transfer:offer',
        transferId: txId,
        targetDeviceId: bob.device.deviceId,
        payload: {
          fileName: 'secret.bin',
          fileSizeBytes: 16,
          transferPath: 'TURN_RELAY',
          quickToken: recvSession.quickToken,
        },
      }),
    );
    await waitForMsg(sockB.messages, (m) => m.type === 'transfer:offer' && m.transferId === txId);

    sockA.ws.send(
      JSON.stringify({
        type: 'transfer:key-exchange',
        transferId: txId,
        targetDeviceId: bob.device.deviceId,
        payload: { ecdhPubB64: 'AAAA', saltB64: 'BBBB' },
      }),
    );
    const kx = await waitForMsg(sockB.messages, (m) => m.type === 'transfer:key-exchange' && m.transferId === txId);
    assert.equal(kx.payload.ecdhPubB64, 'AAAA');

    const cipherSample = Buffer.from('encrypted-payload').toString('base64');
    sockA.ws.send(
      JSON.stringify({
        type: 'transfer:chunk',
        transferId: txId,
        targetDeviceId: bob.device.deviceId,
        payload: {
          index: 0,
          totalChunks: 1,
          cipherB64: cipherSample,
          ivB64: 'MTIzNDU2Nzg5MDEy',
          authTagB64: 'dGFn',
          e2eeAlg: 'X25519-AES-256-GCM',
        },
      }),
    );
    const rxChunk = await waitForMsg(sockB.messages, (m) => m.type === 'transfer:chunk' && m.transferId === txId);
    assert.equal(rxChunk.payload.cipherB64, cipherSample);
    assert.equal(rxChunk.payload.e2eeAlg, 'X25519-AES-256-GCM');

    // 4. Health endpoint exposes relay metrics
    const health = await (await fetch(`${baseUrl}/health`)).json();
    assert.equal(health.status, 'ok');
    assert.ok(health.relay.onlineDevices >= 2);
    assert.ok(health.relay.relayFramesForwarded >= 3);
    assert.ok(health.relay.relayBytesForwarded > 0);

    sockA.ws.close();
    sockB.ws.close();
  } finally {
    await backend.close();
  }
});
