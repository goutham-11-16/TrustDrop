#!/usr/bin/env node
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import QRCode from 'qrcode';
import {
  DEFAULT_SERVER_URL,
  DEFAULT_WEB_ORIGIN,
  computeFileSha256,
  createX25519Session,
  decryptChunk,
  deriveAesKey,
  encryptChunk,
  openWs,
  registerCliDevice,
  zipDirectoryToTemp,
} from '../src/client.mjs';

function parseArgs(argv) {
  const args = { _: [], server: DEFAULT_SERVER_URL, web: DEFAULT_WEB_ORIGIN, out: '.' };
  for (let i = 0; i < argv.length; i++) {
    const a = argv[i];
    if (a === '--server' && argv[i + 1]) args.server = argv[++i];
    else if (a === '--web' && argv[i + 1]) args.web = argv[++i];
    else if (a === '--out' && argv[i + 1]) args.out = argv[++i];
    else args._.push(a);
  }
  return args;
}

async function runSend(targetPath, opts) {
  if (!targetPath || !fs.existsSync(targetPath)) {
    console.error(`Path not found: ${targetPath || '(missing)'}`);
    process.exit(1);
  }
  const stat = fs.statSync(targetPath);
  const zipped = stat.isDirectory() ? zipDirectoryToTemp(targetPath) : null;
  const filePath = zipped ? zipped.filePath : path.resolve(targetPath);
  const fileName = zipped ? zipped.fileName : path.basename(filePath);
  const fileSizeBytes = fs.statSync(filePath).size;
  const sha256Expected = await computeFileSha256(filePath);

  const auth = await registerCliDevice(opts.server);
  const sessionRes = await fetch(`${opts.server.replace(/\/+$/, '')}/api/v1/transfers/quick-session`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${auth.token}` },
    body: JSON.stringify({ role: 'send', fileSummary: [{ name: fileName, sizeBytes: fileSizeBytes }] }),
  });
  const session = await sessionRes.json();
  const shareUrl = `${opts.web.replace(/\/+$/, '')}/?quick-send=${encodeURIComponent(session.quickToken)}`;
  const qrAscii = await QRCode.toString(shareUrl, { type: 'terminal', small: true });

  console.log(`\nSending: ${fileName} (${fileSizeBytes} bytes)`);
  console.log(`Room Phrase: ${session.roomPhrase}`);
  console.log(`Web / App Link: ${shareUrl}\n`);
  console.log(qrAscii);
  console.log('Waiting for receiver to connect (Ctrl+C to cancel)...');

  const ws = await openWs(opts.server, auth.token);
  await new Promise((resolve, reject) => {
    const e2eeMap = new Map();
    const ackWaiters = new Map();
    ws.on('message', async (raw) => {
      const msg = JSON.parse(raw.toString('utf8'));
      const transferId = msg.transferId;
      if (msg.type === 'transfer:p2p-endpoint' && msg.payload?.quickPull && msg.payload?.quickToken === session.quickToken) {
        const txId = `tx_${crypto.randomUUID().replace(/-/g, '').slice(0, 12)}`;
        const peerDev = msg.fromDeviceId;
        const kp = createX25519Session();
        const saltB64 = crypto.randomBytes(16).toString('base64');
        e2eeMap.set(txId, { kp, saltB64, aesKey: null });

        ws.send(JSON.stringify({
          type: 'transfer:offer',
          transferId: txId,
          targetDeviceId: peerDev,
          payload: { fileName, fileSizeBytes, sha256Expected, transferPath: 'TURN_RELAY', quickToken: session.quickToken },
        }));
        ws.send(JSON.stringify({
          type: 'transfer:key-exchange',
          transferId: txId,
          targetDeviceId: peerDev,
          payload: { ecdhPubB64: kp.rawPubB64, saltB64 },
        }));
      } else if (msg.type === 'transfer:key-exchange' && e2eeMap.has(transferId)) {
        const entry = e2eeMap.get(transferId);
        entry.aesKey = deriveAesKey(entry.kp.privateKey, msg.payload.ecdhPubB64, msg.payload.saltB64 || entry.saltB64);
      } else if (msg.type === 'transfer:accept') {
        const peerDev = msg.fromDeviceId;
        await new Promise((r) => setTimeout(r, 150));
        const entry = e2eeMap.get(transferId);
        const chunkSize = 64 * 1024;
        const totalChunks = Math.max(1, Math.ceil(fileSizeBytes / chunkSize));
        const fd = fs.openSync(filePath, 'r');
        try {
          for (let i = 0; i < totalChunks; i++) {
            const toRead = Math.min(chunkSize, fileSizeBytes - i * chunkSize);
            const buf = Buffer.alloc(toRead);
            if (toRead > 0) fs.readSync(fd, buf, 0, toRead, i * chunkSize);
            const payload = entry?.aesKey
              ? { index: i, offset: i * chunkSize, totalChunks, ...encryptChunk(entry.aesKey, buf), fileName, fileSizeBytes }
              : { index: i, offset: i * chunkSize, totalChunks, dataB64: buf.toString('base64'), fileName, fileSizeBytes };
            ws.send(JSON.stringify({ type: 'transfer:chunk', transferId, targetDeviceId: peerDev, payload }));
            if (i % 12 === 11) await new Promise((r) => setTimeout(r, 10));
          }
        } finally {
          fs.closeSync(fd);
        }
        ws.send(JSON.stringify({
          type: 'transfer:complete',
          transferId,
          targetDeviceId: peerDev,
          payload: { fileName, fileSizeBytes, sha256Hash: sha256Expected, transferPath: 'TURN_RELAY', sha256Verified: true },
        }));
        console.log(`\nTransfer complete: ${fileName} (${sha256Expected})`);
        ws.close();
        zipped?.cleanup();
        resolve();
      } else if (msg.type === 'transfer:reject') {
        ws.close();
        zipped?.cleanup();
        reject(new Error('Transfer rejected by receiver'));
      }
    });
    ws.on('error', (err) => { zipped?.cleanup(); reject(err); });
  });
}

async function runReceive(codeOrNull, opts) {
  const auth = await registerCliDevice(opts.server);
  const ws = await openWs(opts.server, auth.token);
  let targetSession = null;

  if (codeOrNull) {
    let clean = codeOrNull.trim();
    if (clean.includes('quick-send=')) clean = new URL(clean).searchParams.get('quick-send') || clean;
    else if (clean.includes('quick=')) clean = new URL(clean).searchParams.get('quick') || clean;
    const res = await fetch(`${opts.server.replace(/\/+$/, '')}/api/v1/transfers/quick-session/${encodeURIComponent(clean)}`, {
      headers: { Authorization: `Bearer ${auth.token}` },
    });
    if (!res.ok) throw new Error(`Session lookup failed (${res.status}): ${await res.text()}`);
    targetSession = await res.json();
    console.log(`Connected to ${targetSession.displayName} (${targetSession.deviceName})`);
    ws.send(JSON.stringify({
      type: 'transfer:p2p-endpoint',
      transferId: targetSession.quickToken,
      targetDeviceId: targetSession.deviceId,
      payload: { quickPull: true, quickToken: targetSession.quickToken },
    }));
  } else {
    const res = await fetch(`${opts.server.replace(/\/+$/, '')}/api/v1/transfers/quick-session`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: `Bearer ${auth.token}` },
      body: JSON.stringify({ role: 'receive' }),
    });
    const session = await res.json();
    const shareUrl = `${opts.web.replace(/\/+$/, '')}/?quick=${encodeURIComponent(session.quickToken)}`;
    console.log(`\nRoom Phrase: ${session.roomPhrase}`);
    console.log(`Web / App Link: ${shareUrl}\n`);
    console.log(await QRCode.toString(shareUrl, { type: 'terminal', small: true }));
    console.log('Waiting for incoming file...');
  }

  await new Promise((resolve, reject) => {
    const rxState = new Map();
    const e2eeMap = new Map();
    ws.on('message', async (raw) => {
      const msg = JSON.parse(raw.toString('utf8'));
      const txId = msg.transferId;
      if (msg.type === 'transfer:offer') {
        rxState.set(txId, {
          fileName: path.basename(msg.payload.fileName || 'received.bin'),
          sha256Expected: msg.payload.sha256Expected || '',
          chunks: new Map(),
          totalChunks: 1,
        });
        ws.send(JSON.stringify({ type: 'transfer:accept', transferId: txId, targetDeviceId: msg.fromDeviceId, payload: {} }));
      } else if (msg.type === 'transfer:key-exchange') {
        const kp = createX25519Session();
        const saltB64 = msg.payload.saltB64;
        const aesKey = deriveAesKey(kp.privateKey, msg.payload.ecdhPubB64, saltB64);
        e2eeMap.set(txId, { kp, aesKey });
        ws.send(JSON.stringify({
          type: 'transfer:key-exchange',
          transferId: txId,
          targetDeviceId: msg.fromDeviceId,
          payload: { ecdhPubB64: kp.rawPubB64, saltB64 },
        }));
      } else if (msg.type === 'transfer:chunk') {
        const rx = rxState.get(txId);
        if (!rx) return;
        rx.totalChunks = Number(msg.payload.totalChunks || rx.totalChunks);
        const bytes = msg.payload.cipherB64
          ? decryptChunk(e2eeMap.get(txId).aesKey, msg.payload.cipherB64, msg.payload.ivB64, msg.payload.authTagB64)
          : Buffer.from(msg.payload.dataB64 || '', 'base64');
        rx.chunks.set(Number(msg.payload.index || 0), bytes);
        if (rx.chunks.size % 4 === 0 || rx.chunks.size === rx.totalChunks) {
          ws.send(JSON.stringify({
            type: 'transfer:chunk-ack',
            transferId: txId,
            targetDeviceId: msg.fromDeviceId,
            payload: { index: Number(msg.payload.index || 0) },
          }));
        }
      } else if (msg.type === 'transfer:complete') {
        const rx = rxState.get(txId);
        if (!rx) return;
        fs.mkdirSync(opts.out, { recursive: true });
        const outPath = path.join(opts.out, rx.fileName);
        const ordered = [];
        for (let i = 0; i < rx.totalChunks; i++) ordered.push(rx.chunks.get(i) || Buffer.alloc(0));
        fs.writeFileSync(outPath, Buffer.concat(ordered));
        const actualSha = await computeFileSha256(outPath);
        const expected = String(msg.payload.sha256Hash || rx.sha256Expected || '');
        if (expected.startsWith('sha256:') && actualSha !== expected) {
          throw new Error(`SHA-256 mismatch: ${actualSha} != ${expected}`);
        }
        console.log(`Saved ${outPath} (${actualSha})`);
        ws.close();
        resolve();
      }
    });
    ws.on('error', reject);
  });
}

const args = parseArgs(process.argv.slice(2));
const cmd = args._[0];
if (cmd === 'send') {
  await runSend(args._[1], args);
} else if (cmd === 'receive') {
  await runReceive(args._[1] || null, args);
} else {
  console.log('Usage:\n  trustdrop send <file-or-folder> [--server <url>]\n  trustdrop receive [roomPhrase-or-link] [--out <dir>] [--server <url>]');
}
