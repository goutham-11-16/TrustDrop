import crypto from 'node:crypto';

export function fromBase64Url(input) {
  const s = String(input || '').trim().replace(/-/g, '+').replace(/_/g, '/');
  const pad = (4 - (s.length % 4)) % 4;
  return Buffer.from(s + '='.repeat(pad), 'base64');
}

export function toBase64Url(buf) {
  return Buffer.from(buf)
    .toString('base64')
    .replace(/=/g, '')
    .replace(/\+/g, '-')
    .replace(/\//g, '_');
}

/**
 * Minimal deterministic CBOR decoder covering COSE keys and WebAuthn attestationObjects.
 */
export function decodeCbor(buf) {
  const bytes = Buffer.isBuffer(buf) ? buf : Buffer.from(buf);
  let pos = 0;

  function readUint(ai) {
    if (ai < 24) return ai;
    if (ai === 24) return bytes[pos++];
    if (ai === 25) {
      const v = bytes.readUInt16BE(pos);
      pos += 2;
      return v;
    }
    if (ai === 26) {
      const v = bytes.readUInt32BE(pos);
      pos += 4;
      return v;
    }
    if (ai === 27) {
      const v = Number(bytes.readBigUInt64BE(pos));
      pos += 8;
      return v;
    }
    throw new Error(`Unsupported CBOR length info: ${ai}`);
  }

  function readItem() {
    if (pos >= bytes.length) throw new Error('Unexpected end of CBOR');
    const initial = bytes[pos++];
    const major = initial >> 5;
    const ai = initial & 0x1f;

    switch (major) {
      case 0:
        return readUint(ai);
      case 1:
        return -1 - readUint(ai);
      case 2: {
        const len = readUint(ai);
        const slice = bytes.subarray(pos, pos + len);
        pos += len;
        return slice;
      }
      case 3: {
        const len = readUint(ai);
        const str = bytes.subarray(pos, pos + len).toString('utf8');
        pos += len;
        return str;
      }
      case 4: {
        const len = readUint(ai);
        const arr = [];
        for (let i = 0; i < len; i++) arr.push(readItem());
        return arr;
      }
      case 5: {
        const len = readUint(ai);
        const map = new Map();
        for (let i = 0; i < len; i++) {
          const k = readItem();
          const v = readItem();
          map.set(k, v);
        }
        return map;
      }
      case 6: {
        readUint(ai); // tag
        return readItem();
      }
      case 7: {
        if (ai === 20) return false;
        if (ai === 21) return true;
        if (ai === 22 || ai === 23) return null;
        throw new Error(`Unsupported CBOR simple value: ${ai}`);
      }
      default:
        throw new Error(`Unsupported CBOR major type: ${major}`);
    }
  }

  return readItem();
}

const EC_P256_SPKI_PREFIX = Buffer.from('3059301306072a8648ce3d020106082a8648ce3d03010703420004', 'hex');
const ED25519_SPKI_PREFIX = Buffer.from('302a300506032b6570032100', 'hex');

function httpError(statusCode, message) {
  const err = new Error(message);
  err.statusCode = statusCode;
  return err;
}

function encodeDerLength(len) {
  if (len < 0x80) return Buffer.from([len]);
  if (len <= 0xff) return Buffer.from([0x81, len]);
  return Buffer.from([0x82, (len >> 8) & 0xff, len & 0xff]);
}

function encodeDerInteger(buf) {
  let clean = Buffer.from(buf);
  while (clean.length > 1 && clean[0] === 0x00) clean = clean.subarray(1);
  if (clean[0] & 0x80) clean = Buffer.concat([Buffer.from([0x00]), clean]);
  return Buffer.concat([Buffer.from([0x02]), encodeDerLength(clean.length), clean]);
}

function encodeRsaSpkiFromNAndE(nBuf, eBuf) {
  const nInt = encodeDerInteger(nBuf);
  const eInt = encodeDerInteger(eBuf);
  const seqBody = Buffer.concat([nInt, eInt]);
  const rsaKeyDer = Buffer.concat([Buffer.from([0x30]), encodeDerLength(seqBody.length), seqBody]);
  const bitString = Buffer.concat([Buffer.from([0x03]), encodeDerLength(rsaKeyDer.length + 1), Buffer.from([0x00]), rsaKeyDer]);
  const rsaOid = Buffer.from('300d06092a864886f70d0101010500', 'hex');
  const outerBody = Buffer.concat([rsaOid, bitString]);
  return Buffer.concat([Buffer.from([0x30]), encodeDerLength(outerBody.length), outerBody]);
}

export function coseKeyToSpkiBase64(coseMap) {
  if (!(coseMap instanceof Map)) {
    throw httpError(400, 'Invalid COSE public key');
  }
  const kty = coseMap.get(1);
  const alg = coseMap.get(3);

  // OKP Ed25519 (EdDSA, alg = -8, crv = 6)
  if (kty === 1 && alg === -8 && coseMap.get(-1) === 6) {
    const rawX = coseMap.get(-2);
    if (!rawX) throw httpError(400, 'Missing Ed25519 coordinate');
    const x = Buffer.from(rawX);
    if (x.length !== 32) {
      throw httpError(400, 'Invalid Ed25519 public key length');
    }
    return {
      alg: -8,
      publicKeySpki: Buffer.concat([ED25519_SPKI_PREFIX, x]).toString('base64'),
    };
  }

  // EC2 P-256 (ES256, alg = -7)
  if (kty === 2 && alg === -7 && coseMap.get(-1) === 1) {
    const rawX = coseMap.get(-2);
    const rawY = coseMap.get(-3);
    if (!rawX || !rawY) throw httpError(400, 'Missing P-256 coordinates');
    const x = Buffer.from(rawX);
    const y = Buffer.from(rawY);
    if (x.length !== 32 || y.length !== 32) {
      throw httpError(400, 'Invalid P-256 coordinate length');
    }
    return {
      alg: -7,
      publicKeySpki: Buffer.concat([EC_P256_SPKI_PREFIX, x, y]).toString('base64'),
    };
  }

  // RSA RS256 (alg = -257)
  if (kty === 3 && alg === -257) {
    const rawN = coseMap.get(-1);
    const rawE = coseMap.get(-2);
    if (!rawN || !rawE) throw httpError(400, 'Missing RSA key components');
    const n = Buffer.from(rawN);
    const e = Buffer.from(rawE);
    return {
      alg: -257,
      publicKeySpki: encodeRsaSpkiFromNAndE(n, e).toString('base64'),
    };
  }

  throw httpError(400, `Unsupported WebAuthn key algorithm kty=${kty}, alg=${alg}`);
}

/**
 * Extracts verified credentialId, SPKI public key, and signCount from WebAuthn registration response.
 */
export function verifyPasskeyRegistration({ registrationJson, expectedChallenge, expectedRpId }) {
  let payload;
  try {
    payload = typeof registrationJson === 'string' ? JSON.parse(registrationJson) : registrationJson;
  } catch {
    throw httpError(400, 'Invalid passkey registration JSON');
  }
  const response = payload?.response;
  if (!response || typeof response !== 'object') {
    throw httpError(400, 'Missing passkey registration response');
  }
  if (!response.clientDataJSON || !response.attestationObject) {
    throw httpError(400, 'Passkey registration missing clientDataJSON or attestationObject');
  }

  let clientData;
  try {
    const clientDataBuf = fromBase64Url(response.clientDataJSON);
    clientData = JSON.parse(clientDataBuf.toString('utf8'));
  } catch {
    throw httpError(400, 'Invalid passkey clientDataJSON');
  }
  if (clientData?.type !== 'webauthn.create') {
    throw httpError(400, 'Invalid clientData type for registration');
  }
  if (clientData.challenge !== expectedChallenge) {
    throw httpError(400, 'Passkey registration challenge mismatch');
  }

  let authData;
  try {
    const attObjBuf = fromBase64Url(response.attestationObject);
    const attObj = decodeCbor(attObjBuf);
    const rawAuthData = attObj instanceof Map ? attObj.get('authData') : null;
    if (!rawAuthData) throw httpError(400, 'Missing authenticatorData in attestationObject');
    authData = Buffer.from(rawAuthData);
  } catch (err) {
    if (err?.statusCode) throw err;
    throw httpError(400, `Invalid passkey CBOR attestation: ${err.message}`);
  }
  if (authData.length < 55) {
    throw httpError(400, 'Malformed authenticatorData');
  }

  const rpIdHash = authData.subarray(0, 32);
  const expectedRpHash = crypto.createHash('sha256').update(expectedRpId).digest();
  if (!crypto.timingSafeEqual(rpIdHash, expectedRpHash)) {
    throw httpError(400, 'Passkey RP ID mismatch');
  }

  const flags = authData[32];
  const hasUserPresent = (flags & 0x01) !== 0;
  const hasAttestedCred = (flags & 0x40) !== 0;
  if (!hasUserPresent || !hasAttestedCred) {
    throw httpError(400, 'Passkey credential attestation missing UP/AT flags');
  }

  const signCount = authData.readUInt32BE(33);
  const credIdLen = authData.readUInt16BE(53);
  if (55 + credIdLen > authData.length) {
    throw httpError(400, 'Malformed passkey credential length');
  }
  const credIdBuf = authData.subarray(55, 55 + credIdLen);
  const credentialId = toBase64Url(credIdBuf);

  const coseKeyBytes = authData.subarray(55 + credIdLen);
  let extracted;
  if (response.publicKey && typeof response.publicKey === 'string') {
    const spkiBuf = fromBase64Url(response.publicKey);
    try {
      crypto.createPublicKey({ key: spkiBuf, format: 'der', type: 'spki' });
    } catch {
      throw httpError(400, 'Invalid passkey SPKI public key');
    }
    extracted = {
      alg: Number(response.publicKeyAlgorithm || -7),
      publicKeySpki: spkiBuf.toString('base64'),
    };
  } else {
    let coseMap;
    try {
      coseMap = decodeCbor(coseKeyBytes);
    } catch (err) {
      throw httpError(400, `Invalid passkey COSE public key CBOR: ${err.message}`);
    }
    extracted = coseKeyToSpkiBase64(coseMap);
  }

  return {
    credentialId,
    publicKeySpki: extracted.publicKeySpki,
    alg: extracted.alg,
    signCount,
  };
}

/**
 * Verifies WebAuthn login assertion signature against stored SPKI public key.
 */
export function verifyPasskeyAssertion({
  assertionJson,
  expectedChallenge,
  expectedRpId,
  publicKeySpki,
}) {
  let payload;
  try {
    payload = typeof assertionJson === 'string' ? JSON.parse(assertionJson) : assertionJson;
  } catch {
    throw httpError(401, 'Invalid passkey assertion JSON');
  }
  const response = payload?.response;
  if (!response || typeof response !== 'object') {
    throw httpError(401, 'Missing passkey assertion response');
  }
  if (!response.clientDataJSON || !response.authenticatorData || !response.signature) {
    throw httpError(401, 'Passkey assertion missing required signature fields');
  }

  let clientDataBuf;
  let clientData;
  try {
    clientDataBuf = fromBase64Url(response.clientDataJSON);
    clientData = JSON.parse(clientDataBuf.toString('utf8'));
  } catch {
    throw httpError(401, 'Invalid passkey clientDataJSON');
  }
  if (clientData?.type !== 'webauthn.get') {
    throw httpError(401, 'Invalid clientData type for passkey login');
  }
  if (clientData.challenge !== expectedChallenge) {
    throw httpError(401, 'Passkey login challenge mismatch');
  }

  const authData = fromBase64Url(response.authenticatorData);
  if (authData.length < 37) {
    throw httpError(401, 'Malformed assertion authenticatorData');
  }
  const rpIdHash = authData.subarray(0, 32);
  const expectedRpHash = crypto.createHash('sha256').update(expectedRpId).digest();
  if (!crypto.timingSafeEqual(rpIdHash, expectedRpHash)) {
    throw httpError(401, 'Passkey RP ID mismatch');
  }
  const flags = authData[32];
  if ((flags & 0x01) === 0) {
    throw httpError(401, 'Passkey user-presence check failed');
  }
  const signCount = authData.readUInt32BE(33);

  const clientDataHash = crypto.createHash('sha256').update(clientDataBuf).digest();
  const signedData = Buffer.concat([authData, clientDataHash]);
  const sigBuf = fromBase64Url(response.signature);

  let keyObj;
  try {
    keyObj = crypto.createPublicKey({
      key: Buffer.from(publicKeySpki, 'base64'),
      format: 'der',
      type: 'spki',
    });
  } catch {
    throw httpError(401, 'Stored passkey public key is invalid');
  }

  const digestAlg = keyObj.asymmetricKeyType === 'ed25519' ? null : 'sha256';
  let valid = false;
  try {
    valid = crypto.verify(digestAlg, signedData, keyObj, sigBuf);
  } catch {
    valid = false;
  }
  if (!valid) {
    throw httpError(401, 'Passkey cryptographic signature invalid');
  }
  return { signCount };
}
