import { base64ToBytes, bytesToBase64Export } from './crypto';

export const E2EE_ALG = 'X25519-AES-256-GCM';

export interface EphemeralKeyPair {
  privateKey: CryptoKey;
  publicKeyRawB64: string;
}

export async function generateEphemeralX25519(): Promise<EphemeralKeyPair | null> {
  try {
    const kp = (await crypto.subtle.generateKey(
      { name: 'X25519' } as KeyAlgorithm,
      true,
      ['deriveBits'],
    )) as CryptoKeyPair;
    const rawPub = new Uint8Array(await crypto.subtle.exportKey('raw', kp.publicKey));
    return {
      privateKey: kp.privateKey,
      publicKeyRawB64: bytesToBase64Export(rawPub),
    };
  } catch {
    return null;
  }
}

export async function deriveSharedAesGcmKey(
  localPrivateKey: CryptoKey,
  remotePublicRawB64: string,
  saltB64: string,
): Promise<CryptoKey> {
  const remoteBytes = base64ToBytes(remotePublicRawB64);
  const remotePub = await crypto.subtle.importKey(
    'raw',
    remoteBytes as BufferSource,
    { name: 'X25519' } as KeyAlgorithm,
    false,
    [],
  );
  const sharedBits = await crypto.subtle.deriveBits(
    { name: 'X25519', public: remotePub } as unknown as EcdhKeyDeriveParams,
    localPrivateKey,
    256,
  );
  const hkdfKey = await crypto.subtle.importKey('raw', sharedBits, 'HKDF', false, ['deriveKey']);
  const salt = base64ToBytes(saltB64);
  return crypto.subtle.deriveKey(
    {
      name: 'HKDF',
      hash: 'SHA-256',
      salt: salt as BufferSource,
      info: new TextEncoder().encode('trustdrop-e2ee-v1'),
    },
    hkdfKey,
    { name: 'AES-GCM', length: 256 },
    false,
    ['encrypt', 'decrypt'],
  );
}

export async function encryptChunkAesGcm(
  key: CryptoKey,
  plaintext: Uint8Array,
): Promise<{ cipherB64: string; ivB64: string; e2eeAlg: string }> {
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const encrypted = new Uint8Array(
    await crypto.subtle.encrypt({ name: 'AES-GCM', iv }, key, plaintext as BufferSource),
  );
  return {
    cipherB64: bytesToBase64Export(encrypted),
    ivB64: bytesToBase64Export(iv),
    e2eeAlg: E2EE_ALG,
  };
}

export async function decryptChunkAesGcm(
  key: CryptoKey,
  cipherB64: string,
  ivB64: string,
  authTagB64?: string,
): Promise<Uint8Array> {
  const iv = base64ToBytes(ivB64);
  const cipher = base64ToBytes(cipherB64);
  let combined = cipher;
  if (authTagB64) {
    const tag = base64ToBytes(authTagB64);
    combined = new Uint8Array(cipher.length + tag.length);
    combined.set(cipher, 0);
    combined.set(tag, cipher.length);
  }
  const plain = await crypto.subtle.decrypt(
    { name: 'AES-GCM', iv: iv as BufferSource },
    key,
    combined as BufferSource,
  );
  return new Uint8Array(plain);
}

export function randomSaltB64(): string {
  return bytesToBase64Export(crypto.getRandomValues(new Uint8Array(16)));
}
