import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { WebSocket } from 'ws';

export const DEFAULT_SERVER_URL = 'https://3000-agrfsfzpytccx5pfvelbqk77cu.instabox.tech';
export const DEFAULT_WEB_ORIGIN = 'https://trustdrop-app-1116.web.app';

const CRC32_TABLE = (() => {
  const tbl = new Uint32Array(256);
  for (let i = 0; i < 256; i++) {
    let c = i;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    tbl[i] = c >>> 0;
  }
  return tbl;
})();

function crc32(buf) {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) c = CRC32_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

export function zipDirectoryToTemp(dirPath) {
  const baseName = path.basename(path.resolve(dirPath));
  const outPath = path.join(os.tmpdir(), `${baseName}-${Date.now()}.zip`);
  const entries = [];
  function walk(cur, prefix) {
    for (const ent of fs.readdirSync(cur, { withFileTypes: true })) {
      const full = path.join(cur, ent.name);
      const rel = prefix ? `${prefix}/${ent.name}` : ent.name;
      if (ent.isDirectory()) walk(full, rel);
      else if (ent.isFile()) entries.push({ rel, full });
    }
  }
  walk(dirPath, baseName);

  const chunks = [];
  const central = [];
  let offset = 0;
  for (const { rel, full } of entries) {
    const nameBytes = Buffer.from(rel, 'utf8');
    const data = fs.readFileSync(full);
    const crc = crc32(data);
    const size = data.length;
    const lh = Buffer.alloc(30 + nameBytes.length);
    lh.writeUInt32LE(0x04034b50, 0);
    lh.writeUInt16LE(20, 4);
    lh.writeUInt16LE(0x0800, 6);
    lh.writeUInt32LE(crc, 14);
    lh.writeUInt32LE(size, 18);
    lh.writeUInt32LE(size, 22);
    lh.writeUInt16LE(nameBytes.length, 26);
    nameBytes.copy(lh, 30);
    chunks.push(lh, data);

    const cd = Buffer.alloc(46 + nameBytes.length);
    cd.writeUInt32LE(0x02014b50, 0);
    cd.writeUInt16LE(20, 4);
    cd.writeUInt16LE(20, 6);
    cd.writeUInt16LE(0x0800, 8);
    cd.writeUInt32LE(crc, 16);
    cd.writeUInt32LE(size, 20);
    cd.writeUInt32LE(size, 24);
    cd.writeUInt16LE(nameBytes.length, 28);
    cd.writeUInt32LE(offset, 42);
    nameBytes.copy(cd, 46);
    central.push(cd);
    offset += lh.length + size;
  }
  const cdBuf = Buffer.concat(central);
  const eocd = Buffer.alloc(22);
  eocd.writeUInt32LE(0x06054b50, 0);
  eocd.writeUInt16LE(central.length, 8);
  eocd.writeUInt16LE(central.length, 10);
  eocd.writeUInt32LE(cdBuf.length, 12);
  eocd.writeUInt32LE(offset, 16);
  fs.writeFileSync(outPath, Buffer.concat([...chunks, cdBuf, eocd]));
  return { filePath: outPath, fileName: `${baseName}.zip`, cleanup: () => fs.rmSync(outPath, { force: true }) };
}

export async function registerCliDevice(serverUrl) {
  const cleanUrl = serverUrl.replace(/\/+$/, '');
  const kp = crypto.generateKeyPairSync('ed25519');
  const publicKey = kp.publicKey.export({ type: 'spki', format: 'der' }).toString('base64');
  const username = `@cli_${crypto.randomBytes(4).toString('hex')}`;
  const res = await fetch(`${cleanUrl}/api/v1/auth/register`, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({
      username,
      displayName: `CLI (${os.hostname()})`,
      deviceName: `${os.hostname()} CLI`,
      deviceType: 'DESKTOP',
      publicKey,
    }),
  });
  if (!res.ok) throw new Error(`Register failed (${res.status}): ${await res.text()}`);
  return res.json();
}

export function wsUrlForServer(serverUrl, token) {
  const base = serverUrl.replace(/\/+$/, '');
  const wsBase = base.startsWith('https://') ? `wss://${base.slice(8)}` : `ws://${base.slice(7)}`;
  return `${wsBase}/ws?token=${encodeURIComponent(token)}`;
}

const X25519_SPKI_PREFIX = Buffer.from('302a300506032b656e032100', 'hex');

export function createX25519Session() {
  const { publicKey, privateKey } = crypto.generateKeyPairSync('x25519');
  const spki = publicKey.export({ type: 'spki', format: 'der' });
  const rawPubB64 = spki.subarray(spki.length - 32).toString('base64');
  return { privateKey, rawPubB64 };
}

export function deriveAesKey(privateKey, remoteRawPubB64, saltB64) {
  const raw = Buffer.from(remoteRawPubB64, 'base64');
  const remotePub = crypto.createPublicKey({
    key: Buffer.concat([X25519_SPKI_PREFIX, raw]),
    format: 'der',
    type: 'spki',
  });
  const shared = crypto.diffieHellman({ privateKey, publicKey: remotePub });
  const derived = crypto.hkdfSync('sha256', shared, Buffer.from(saltB64, 'base64'), Buffer.from('trustdrop-e2ee-v1'), 32);
  return Buffer.from(derived);
}

export function encryptChunk(aesKey, plainBuf) {
  const iv = crypto.randomBytes(12);
  const cipher = crypto.createCipheriv('aes-256-gcm', aesKey, iv);
  const enc = Buffer.concat([cipher.update(plainBuf), cipher.final()]);
  const tag = cipher.getAuthTag();
  return {
    cipherB64: Buffer.concat([enc, tag]).toString('base64'),
    ivB64: iv.toString('base64'),
    e2eeAlg: 'X25519-AES-256-GCM',
  };
}

export function decryptChunk(aesKey, cipherB64, ivB64, authTagB64) {
  const iv = Buffer.from(ivB64, 'base64');
  const raw = Buffer.from(cipherB64, 'base64');
  let enc = raw;
  let tag;
  if (authTagB64) {
    tag = Buffer.from(authTagB64, 'base64');
  } else {
    enc = raw.subarray(0, raw.length - 16);
    tag = raw.subarray(raw.length - 16);
  }
  const decipher = crypto.createDecipheriv('aes-256-gcm', aesKey, iv);
  decipher.setAuthTag(tag);
  return Buffer.concat([decipher.update(enc), decipher.final()]);
}

export function computeFileSha256(filePath) {
  return new Promise((resolve, reject) => {
    const h = crypto.createHash('sha256');
    const rs = fs.createReadStream(filePath);
    rs.on('data', (d) => h.update(d));
    rs.on('end', () => resolve(`sha256:${h.digest('hex')}`));
    rs.on('error', reject);
  });
}

export function openWs(serverUrl, token) {
  return new Promise((resolve, reject) => {
    const ws = new WebSocket(wsUrlForServer(serverUrl, token));
    ws.once('open', () => resolve(ws));
    ws.once('error', reject);
  });
}
