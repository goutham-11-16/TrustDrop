import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { createTrustDropBackend } from '../src/app.js';

function genKey() {
  return crypto.generateKeyPairSync('ed25519', {
    publicKeyEncoding: { type: 'spki', format: 'der' },
    privateKeyEncoding: { type: 'pkcs8', format: 'pem' },
  }).publicKey.toString('base64');
}

async function api(baseUrl, path, { method = 'GET', token, body } = {}) {
  const headers = { 'Content-Type': 'application/json' };
  if (token) headers.Authorization = `Bearer ${token}`;
  const res = await fetch(`${baseUrl}${path}`, {
    method,
    headers,
    body: body ? JSON.stringify(body) : undefined,
  });
  return { status: res.status, data: await res.json() };
}

test('TrustDrop REST edge cases: devices CRUD, contact reject/delete, group roles, history guards', async () => {
  const backend = await createTrustDropBackend({ sqlitePath: ':memory:' });
  const port = await backend.listen(0);
  const baseUrl = `http://127.0.0.1:${port}/api/v1`;

  try {
    const a = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: { username: 'user_alpha', displayName: 'Alpha', deviceName: 'A1', deviceType: 'PHONE', publicKey: genKey() },
    });
    const b = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: { username: 'user_beta', displayName: 'Beta', deviceName: 'B1', deviceType: 'PHONE', publicKey: genKey() },
    });
    const c = await api(baseUrl, '/auth/register', {
      method: 'POST',
      body: { username: 'user_gamma', displayName: 'Gamma', deviceName: 'G1', deviceType: 'DESKTOP', publicKey: genKey() },
    });
    const tokenA = a.data.token;
    const tokenB = b.data.token;
    const tokenC = c.data.token;

    // 1. Add, rename, and delete a secondary device (and forbid deleting current device)
    const dev2 = await api(baseUrl, '/devices', {
      method: 'POST',
      token: tokenA,
      body: { deviceName: 'Alpha Desk', deviceType: 'DESKTOP', publicKey: genKey() },
    });
    assert.equal(dev2.status, 201);

    const renameDev = await api(baseUrl, `/devices/${dev2.data.device.deviceId}`, {
      method: 'PATCH',
      token: tokenA,
      body: { deviceName: 'Alpha Studio' },
    });
    assert.equal(renameDev.status, 200);
    assert.equal(renameDev.data.name, 'Alpha Studio');

    const delCurrent = await api(baseUrl, `/devices/${a.data.device.deviceId}`, {
      method: 'DELETE',
      token: tokenA,
    });
    assert.equal(delCurrent.status, 400);

    const delDev2 = await api(baseUrl, `/devices/${dev2.data.device.deviceId}`, {
      method: 'DELETE',
      token: tokenA,
    });
    assert.equal(delDev2.status, 200);

    // 2. Contact reject flow removes request cleanly on both sides
    await api(baseUrl, '/contacts/request', {
      method: 'POST',
      token: tokenA,
      body: { query: '@user_beta' },
    });
    const bList = await api(baseUrl, '/contacts', { token: tokenB });
    const reqFromA = bList.data.contacts.find((x) => x.userId === a.data.user.userId);
    const rejRes = await api(baseUrl, `/contacts/${reqFromA.contactId}/reject`, {
      method: 'POST',
      token: tokenB,
    });
    assert.equal(rejRes.status, 200);
    const aAfterRej = await api(baseUrl, '/contacts', { token: tokenA });
    assert.equal(aAfterRej.data.contacts.length, 0);

    // 3. Connect A <-> B and A <-> C, then verify group lifecycle & transfer history authorization
    await api(baseUrl, '/contacts/request', { method: 'POST', token: tokenA, body: { query: '@user_beta' } });
    const bReq2 = (await api(baseUrl, '/contacts', { token: tokenB })).data.contacts[0];
    await api(baseUrl, `/contacts/${bReq2.contactId}/accept`, { method: 'POST', token: tokenB });

    await api(baseUrl, '/contacts/request', { method: 'POST', token: tokenA, body: { query: '@user_gamma' } });
    const cReq = (await api(baseUrl, '/contacts', { token: tokenC })).data.contacts[0];
    await api(baseUrl, `/contacts/${cReq.contactId}/accept`, { method: 'POST', token: tokenC });

    // Create empty group, add B, promote B, rename, remove C not allowed by B before admin
    const grp = await api(baseUrl, '/groups', {
      method: 'POST',
      token: tokenA,
      body: { name: 'Core Team', memberUserIds: [b.data.user.userId] },
    });
    assert.equal(grp.status, 201);
    const gid = grp.data.group.groupId;

    const addC = await api(baseUrl, `/groups/${gid}/members`, {
      method: 'POST',
      token: tokenA,
      body: { userId: c.data.user.userId, role: 'MEMBER' },
    });
    assert.equal(addC.status, 201);
    assert.equal(addC.data.group.members.length, 3);

    const promoteB = await api(baseUrl, `/groups/${gid}/members/${b.data.user.userId}`, {
      method: 'PATCH',
      token: tokenA,
      body: { role: 'ADMIN' },
    });
    assert.equal(promoteB.status, 200);

    const renameGrpByAdmin = await api(baseUrl, `/groups/${gid}`, {
      method: 'PATCH',
      token: tokenB,
      body: { name: 'Core Delivery', description: 'Updated description' },
    });
    assert.equal(renameGrpByAdmin.status, 200);
    assert.equal(renameGrpByAdmin.data.group.name, 'Core Delivery');

    const kickC = await api(baseUrl, `/groups/${gid}/members/${c.data.user.userId}`, {
      method: 'DELETE',
      token: tokenB,
    });
    assert.equal(kickC.status, 200);

    // 4. Reject logging transfer history between untrusted users (B and C are NOT contacts)
    const badHist = await api(baseUrl, '/transfers/history', {
      method: 'POST',
      token: tokenB,
      body: {
        senderDeviceId: b.data.device.deviceId,
        receiverDeviceId: c.data.device.deviceId,
        fileName: 'unsolicited.zip',
        fileSizeBytes: 500,
        sha256Hash: 'sha256:000',
        transferPath: 'WEBRTC_P2P',
        status: 'COMPLETED',
        sha256Verified: true,
      },
    });
    assert.equal(badHist.status, 403);

    // Delete contact removes bidirectional trust
    const aContacts = await api(baseUrl, '/contacts', { token: tokenA });
    const contactB = aContacts.data.contacts.find((x) => x.userId === b.data.user.userId);
    const delContact = await api(baseUrl, `/contacts/${contactB.contactId}`, {
      method: 'DELETE',
      token: tokenA,
    });
    assert.equal(delContact.status, 200);

    const bAfterDel = await api(baseUrl, '/contacts', { token: tokenB });
    assert.equal(bAfterDel.data.contacts.length, 0);
  } finally {
    await backend.close();
  }
});
