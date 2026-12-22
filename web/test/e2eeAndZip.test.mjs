import test from 'node:test';
import assert from 'node:assert/strict';
import {
  decryptChunkAesGcm,
  deriveSharedAesGcmKey,
  encryptChunkAesGcm,
  generateEphemeralX25519,
  randomSaltB64,
} from '../src/lib/e2ee.ts';
import { buildStoreZipFile } from '../src/lib/zipStream.ts';

test('X25519 + HKDF + AES-256-GCM encrypts and decrypts relay chunks', async () => {
  const alice = await generateEphemeralX25519();
  const bob = await generateEphemeralX25519();
  assert.ok(alice && bob, 'X25519 keygen supported in Node 22 WebCrypto');

  const salt = randomSaltB64();
  const keyA = await deriveSharedAesGcmKey(alice.privateKey, bob.publicKeyRawB64, salt);
  const keyB = await deriveSharedAesGcmKey(bob.privateKey, alice.publicKeyRawB64, salt);

  const plain = new TextEncoder().encode('TrustDrop E2EE chunk payload 12345');
  const enc = await encryptChunkAesGcm(keyA, plain);
  assert.equal(enc.e2eeAlg, 'X25519-AES-256-GCM');
  const dec = await decryptChunkAesGcm(keyB, enc.cipherB64, enc.ivB64);
  assert.deepEqual(dec, plain);
});

test('buildStoreZipFile creates valid PKZIP archive for folder entries', async () => {
  const f1 = new File(['hello'], 'hello.txt', { type: 'text/plain' });
  const f2 = new File(['world!'], 'sub.txt', { type: 'text/plain' });
  const zip = await buildStoreZipFile(
    [
      { path: 'my-folder/hello.txt', file: f1 },
      { path: 'my-folder/nested/sub.txt', file: f2 },
    ],
    'my-folder',
  );
  assert.equal(zip.name, 'my-folder.zip');
  const buf = new Uint8Array(await zip.arrayBuffer());
  // Local file header signature PK\x03\x04
  assert.equal(buf[0], 0x50);
  assert.equal(buf[1], 0x4b);
  assert.equal(buf[2], 0x03);
  assert.equal(buf[3], 0x04);
  // Contains EOCD signature PK\x05\x06 near the end
  assert.equal(buf[buf.length - 22], 0x50);
  assert.equal(buf[buf.length - 21], 0x4b);
  assert.equal(buf[buf.length - 20], 0x05);
  assert.equal(buf[buf.length - 19], 0x06);
});
