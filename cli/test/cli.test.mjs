import test from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { execFile } from 'node:child_process';
import { createTrustDropBackend } from '../../backend/src/app.js';
import { createX25519Session, decryptChunk, deriveAesKey, encryptChunk, zipDirectoryToTemp } from '../src/client.mjs';

test('CLI X25519 + AES-256-GCM E2EE and folder auto-zip work', () => {
  const alice = createX25519Session();
  const bob = createX25519Session();
  const salt = crypto.randomBytes(16).toString('base64');
  const kA = deriveAesKey(alice.privateKey, bob.rawPubB64, salt);
  const kB = deriveAesKey(bob.privateKey, alice.rawPubB64, salt);
  const plain = Buffer.from('cli-e2ee-payload');
  const enc = encryptChunk(kA, plain);
  const dec = decryptChunk(kB, enc.cipherB64, enc.ivB64);
  assert.deepEqual(dec, plain);

  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'td-cli-dir-'));
  fs.writeFileSync(path.join(tmpDir, 'a.txt'), 'hello');
  const z = zipDirectoryToTemp(tmpDir);
  assert.ok(fs.existsSync(z.filePath));
  assert.ok(z.fileName.endsWith('.zip'));
  z.cleanup();
  fs.rmSync(tmpDir, { recursive: true, force: true });
});

test('CLI send and receive transfer a file end-to-end with roomPhrase + E2EE', async () => {
  const backend = await createTrustDropBackend();
  const port = await backend.listen(0);
  const serverUrl = `http://127.0.0.1:${port}`;
  const tmpDir = fs.mkdtempSync(path.join(os.tmpdir(), 'td-cli-e2e-'));
  const srcFile = path.join(tmpDir, 'hello-cli.txt');
  const outDir = path.join(tmpDir, 'out');
  fs.writeFileSync(srcFile, 'TrustDrop CLI E2EE test file contents!');

  try {
    const senderProc = execFile(process.execPath, ['bin/trustdrop.mjs', 'send', srcFile, '--server', serverUrl], {
      cwd: path.resolve('.'),
    });
    const roomPhrase = await new Promise((resolve, reject) => {
      let buf = '';
      senderProc.stdout.on('data', (d) => {
        buf += d.toString();
        const m = buf.match(/Room Phrase:\s*([^\s]+)/);
        if (m) resolve(m[1]);
      });
      senderProc.on('error', reject);
      setTimeout(() => reject(new Error(`Sender did not print Room Phrase: ${buf}`)), 8000);
    });

    await new Promise((resolve, reject) => {
      execFile(
        process.execPath,
        ['bin/trustdrop.mjs', 'receive', roomPhrase, '--out', outDir, '--server', serverUrl],
        { cwd: path.resolve('.') },
        (err, stdout, stderr) => {
          if (err) return reject(new Error(`${err.message}\n${stdout}\n${stderr}`));
          resolve(stdout);
        },
      );
    });

    const receivedPath = path.join(outDir, 'hello-cli.txt');
    assert.equal(fs.readFileSync(receivedPath, 'utf8'), 'TrustDrop CLI E2EE test file contents!');
    senderProc.kill();
  } finally {
    fs.rmSync(tmpDir, { recursive: true, force: true });
    await backend.close();
  }
});
