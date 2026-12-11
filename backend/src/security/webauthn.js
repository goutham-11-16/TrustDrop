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
    throw new Error('Invalid COSE public key');
  }
  const kty = coseMap.get(1);
  const alg = coseMap.get(3);

  // EC2 P-256 (ES256, alg = -7)
  if (kty === 2 && alg === -7 && coseMap.get(-1) === 1) {
    const x = Buffer.from(coseMap.get(-2));
    const y = Buffer.from(coseMap.get(-3));
    if (x.length !== 32 || y.length !== 32) {
      throw new Error('Invalid P-256 coordinate length');
    }
    return {
      alg: -7,
      publicKeySpki: Buffer.concat([EC_P256_SPKI_PREFIX, x, y]).toString('base64'),
    };
  }

  // RSA RS256 (alg = -257)
  if (kty === 3 && alg === -257) {
    const n = Buffer.from(coseMap.get(-1));
    const e = Buffer.from(coseMap.get(-2));
    return {
      alg: -257,
      publicKeySpki: encodeRsaSpkiFromNAndE(n, e).toString('base64'),
    };
  }

  throw new Error(`Unsupported WebAuthn key algorithm kty=${kty}, alg=${alg}`);
}

/**
 * Extracts verified credentialId, SPKI public key, and signCount from WebAuthn registration response.
 */
export function verifyPasskeyRegistration({ registrationJson, expectedChallenge, expectedRpId }) {
  const payload = typeof registrationJson === 'string' ? JSON.parse(registrationJson) : registrationJson;
  const response = payload?.response || {};

  const clientDataBuf = fromBase64Url(response.clientDataJSON);
  const clientData = JSON.parse(clientDataBuf.toString('utf8'));
  if (clientData.type !== 'webauthn.create') {
    throw new Error('Invalid clientData type for registration');
  }
  if (clientData.challenge !== expectedChallenge) {
    throw new Error('Passkey registration challenge mismatch');
  }

  const attObjBuf = fromBase64Url(response.attestationObject);
  const attObj = decodeCbor(attObjBuf);
  const authData = Buffer.from(attObj.get('authData'));
  if (authData.length < 55) {
    throw new Error('Malformed authenticatorData');
  }

  const rpIdHash = authData.subarray(0, 32);
  const expectedRpHash = crypto.createHash('sha256').update(expectedRpId).digest();
  if (!crypto.timingSafeEqual(rpIdHash, expectedRpHash)) {
    throw new Error('Passkey RP ID mismatch');
  }

  const flags = authData[32];
  const hasUserPresent = (flags & 0x01) !== 0;
  const hasAttestedCred = (flags & 0x40) !== 0;
  if (!hasUserPresent || !hasAttestedCred) {
    throw new Error('Passkey credential attestation missing UP/AT flags');
  }

  const signCount = authData.readUInt32BE(33);
  const credIdLen = authData.readUInt16BE(53);
  const credIdBuf = authData.subarray(55, 55 + credIdLen);
  const credentialId = toBase64Url(credIdBuf);

  const coseKeyBytes = authData.subarray(55 + credIdLen);
  let extracted;
  if (response.publicKey && typeof response.publicKey === 'string') {
    extracted = {
      alg: Number(response.publicKeyAlgorithm || -7),
      publicKeySpki: fromBase64Url(response.publicKey).toString('base64'),
    };
  } else {
    const coseMap = decodeCbor(coseKeyBytes);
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
  const payload = typeof assertionJson === 'string' ? JSON.parse(assertionJson) : assertionJson;
  const response = payload?.response || {};

  const clientDataBuf = fromBase64Url(response.clientDataJSON);
  const clientData = JSON.parse(clientDataBuf.toString('utf8'));
  if (clientData.type !== 'webauthn.get') {
    throw new Error('Invalid clientData type for passkey login');
  }
  if (clientData.challenge !== expectedChallenge) {
    throw new Error('Passkey login challenge mismatch');
  }

  const authData = fromBase64Url(response.authenticatorData);
  if (authData.length < 37) {
    throw new Error('Malformed assertion authenticatorData');
  }
  const rpIdHash = authData.subarray(0, 32);
  const expectedRpHash = crypto.createHash('sha256').update(expectedRpId).digest();
  if (!crypto.timingSafeEqual(rpIdHash, expectedRpHash)) {
    throw new Error('Passkey RP ID mismatch');
  }
  const flags = authData[32];
  if ((flags & 0x01) === 0) {
    throw new Error('Passkey user-presence check failed');
  }
  const signCount = authData.readUInt32BE(33);

  const clientDataHash = crypto.createHash('sha256').update(clientDataBuf).digest();
  const signedData = Buffer.concat([authData, clientDataHash]);
  const sigBuf = fromBase64Url(response.signature);

  const keyObj = crypto.createPublicKey({
    key: Buffer.from(publicKeySpki, 'base64'),
    format: 'der',
    type: 'spki',
  });

  const valid = crypto.verify('sha256', signedData, keyObj, sigBuf);
  if (!valid) {
    throw new Error('Passkey cryptographic signature invalid');
  }
  return { signCount };
}
