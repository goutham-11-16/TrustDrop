import { createSHA256 } from 'hash-wasm';

const DB_NAME = 'trustdrop_keystore_v1';
const STORE_NAME = 'device_keys';
const KEY_ID = 'primary_ed25519';

export interface StoredDeviceKey {
  publicKeySpkiB64: string;
  privateKey: CryptoKey;
  publicKey: CryptoKey;
}

function bytesToBase64(bytes: Uint8Array): string {
  let binary = '';
  const chunk = 0x8000;
  for (let i = 0; i < bytes.length; i += chunk) {
    binary += String.fromCharCode(...bytes.subarray(i, i + chunk));
  }
  return btoa(binary);
}

export function base64ToBytes(b64: string): Uint8Array {
  const bin = atob(b64);
  const out = new Uint8Array(bin.length);
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

export function bytesToBase64Export(bytes: Uint8Array): string {
  return bytesToBase64(bytes);
}

function openKeyDb(): Promise<IDBDatabase> {
  return new Promise((resolve, reject) => {
    const req = indexedDB.open(DB_NAME, 1);
    req.onupgradeneeded = () => {
      const db = req.result;
      if (!db.objectStoreNames.contains(STORE_NAME)) {
        db.createObjectStore(STORE_NAME);
      }
    };
    req.onsuccess = () => resolve(req.result);
    req.onerror = () => reject(req.error);
  });
}

async function readStoredKey(): Promise<StoredDeviceKey | null> {
  const db = await openKeyDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(STORE_NAME, 'readonly');
    const req = tx.objectStore(STORE_NAME).get(KEY_ID);
    req.onsuccess = () => resolve((req.result as StoredDeviceKey | undefined) ?? null);
    req.onerror = () => reject(req.error);
  });
}

async function writeStoredKey(entry: StoredDeviceKey): Promise<void> {
  const db = await openKeyDb();
  return new Promise((resolve, reject) => {
    const tx = db.transaction(STORE_NAME, 'readwrite');
    tx.objectStore(STORE_NAME).put(entry, KEY_ID);
    tx.oncomplete = () => resolve();
    tx.onerror = () => reject(tx.error);
  });
}

export async function getOrCreateDeviceKeyPair(): Promise<StoredDeviceKey> {
  try {
    const existing = await readStoredKey();
    if (existing?.publicKeySpkiB64 && existing.privateKey) {
      return existing;
    }
  } catch {
    // Regenerate if IndexedDB was unavailable or cleared
  }

  const pair = (await crypto.subtle.generateKey(
    { name: 'Ed25519' },
    false,
    ['sign', 'verify'],
  )) as CryptoKeyPair;

  const spki = new Uint8Array(await crypto.subtle.exportKey('spki', pair.publicKey));
  const entry: StoredDeviceKey = {
    publicKeySpkiB64: bytesToBase64(spki),
    privateKey: pair.privateKey,
    publicKey: pair.publicKey,
  };
  try {
    await writeStoredKey(entry);
  } catch {
    // Non-fatal in private browsing
  }
  return entry;
}

export async function signChallengeNonce(nonce: string): Promise<string> {
  const entry = await getOrCreateDeviceKeyPair();
  const data = new TextEncoder().encode(nonce);
  const sigBuf = await crypto.subtle.sign({ name: 'Ed25519' }, entry.privateKey, data);
  return bytesToBase64(new Uint8Array(sigBuf));
}

export async function computeFileSha256(file: File, onProgress?: (fraction: number) => void): Promise<string> {
  const hasher = await createSHA256();
  hasher.init();
  const sliceSize = 2 * 1024 * 1024;
  let offset = 0;
  while (offset < file.size) {
    const end = Math.min(offset + sliceSize, file.size);
    const buf = new Uint8Array(await file.slice(offset, end).arrayBuffer());
    hasher.update(buf);
    offset = end;
    onProgress?.(file.size > 0 ? offset / file.size : 1);
  }
  return `sha256:${hasher.digest('hex')}`;
}

export async function computeBytesSha256(bytes: Uint8Array): Promise<string> {
  const hasher = await createSHA256();
  hasher.init();
  hasher.update(bytes);
  return `sha256:${hasher.digest('hex')}`;
}

export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes <= 0) return '0 B';
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  const idx = Math.min(units.length - 1, Math.floor(Math.log(bytes) / Math.log(1024)));
  const val = bytes / 1024 ** idx;
  return `${val >= 100 || idx === 0 ? val.toFixed(0) : val.toFixed(1)} ${units[idx]}`;
}

export function formatSpeed(bytesPerSec: number): string {
  if (!Number.isFinite(bytesPerSec) || bytesPerSec <= 0) return '0 B/s';
  return `${formatBytes(bytesPerSec)}/s`;
}

export function formatEta(remainingBytes: number, bytesPerSec: number): string {
  if (!Number.isFinite(bytesPerSec) || bytesPerSec <= 1024 || remainingBytes <= 0) return '—';
  const sec = Math.ceil(remainingBytes / bytesPerSec);
  if (sec < 60) return `${sec}s`;
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  return s > 0 ? `${m}m ${s}s` : `${m}m`;
}
