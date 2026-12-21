# TrustDrop Security & Threat Model

This document describes TrustDrop's cryptographic primitives, authentication lifecycle, trust boundaries, and known limitations as implemented in `backend/`, `app/`, `desktop/`, and `web/`.

---

## 1. Device Identity & Authentication

- **Per-Device Ed25519 Keypairs**:
  - Each device generates a local **Ed25519** keypair (Android Keystore / Desktop Tink / WebCrypto) and registers its SPKI public key with the backend (`devices.public_key`, displayed as `ED25519: XX:XX:...` SHA-256 fingerprint).
  - Re-authentication (`/auth/challenge` → `/auth/verify`) signs a server-issued nonce with the device's private key, verified via `crypto.verify(null, nonce, keyObj, sig)` in `backend/src/security/crypto.js`.
- **Short-Lived JWTs & Rotating Refresh Tokens**:
  - Access tokens are `HS256` JWTs (`expiresInSeconds = 900` by default) bound to `(userId, deviceId, jti)`.
  - Refresh tokens (`tdrt_...`, 256-bit random) are stored **only as SHA-256 hashes** in `refresh_tokens`, rotated on every `/auth/refresh` call, and tracked by `family_id` so reuse of a rotated token revokes the entire token family.
  - Logging out or revoking a device inserts the access token `jti` into `revoked_tokens`, sets `devices.revoked_at`, and closes active WebSockets with code `4001`.
- **Account Recovery & Linking**:
  - **Recovery Key**: `TD-REC-...` (120-bit Base32 entropy), stored SHA-256 hashed and compared with `crypto.timingSafeEqual`.
  - **Invite Code**: `TD-XXXX-XXXX-XXXX` (60-bit Base32 entropy) for contact discovery without exposing emails.
  - **Google Sign-In / Passkeys**: Verified server-side via Firebase ID tokens and WebAuthn (`ES256`, `RS256`, `Ed25519`).

---

## 2. Authorization & Signaling Access Control

Before relaying any `transfer:offer`, WebRTC SDP/ICE, or `transfer:chunk` frame (`backend/src/ws/signaling.js`), the signaling hub verifies:
1. Both sender and target devices exist and `revoked_at IS NULL`.
2. Transfer is authorized by one of:
   - **Own device** (`targetDevice.user_id === sender.userId`)
   - **Shared household device** (`shared_device_access` membership, e.g. family Android TV)
   - **Accepted trusted contact** (`contacts.status = 'ACCEPTED'` and not `'BLOCK'`)
   - **Active Quick Transfer QR session** (`quick_drop_sessions` within 10-minute TTL, still checking block list)
3. Unauthorized signaling is rejected with `TRUST_DENIED`.

---

## 3. Transport Threat Model

| Transport Path | Confidentiality & Integrity | Trust Boundary / What Can Observe Data |
| --- | --- | --- |
| **1. Local LAN (`LAN_DIRECT`)** | Local HTTP + per-transfer **SHA-256** verification | Local Wi-Fi subnet (devices on the same LAN; peer must be accepted/quick-token authorized). |
| **2. WebRTC P2P (`WEBRTC_P2P`)** | **DTLS-encrypted** DataChannel + **SHA-256** verification | End-to-end encrypted between peers. STUN/TURN (`coturn` with HMAC-SHA1 time-limited credentials) relays encrypted DTLS packets only when NAT traversal requires it. |
| **3. WebSocket Relay (`TURN_RELAY` fallback)** | **TLS (`wss://`)** in transit + **SHA-256** verification | Protected from network eavesdroppers by TLS, **but relayed in-memory through the TrustDrop signaling server as Base64 chunks (`dataB64`)**. |

---

## 4. Known Security Boundaries & Hardening Roadmap

1. **WSS Relay Payload Confidentiality**:
   - Currently, the `wss://` relay path relies on **transport-layer TLS** and server-side `TRUST_DENIED` authorization; it does **not** yet wrap `transfer:chunk` payloads in an additional sender-to-receiver E2EE envelope (e.g., X25519 + AES-GCM) above TLS.
   - **Mitigation today**: TrustDrop prioritizes `LAN_DIRECT` and DTLS-encrypted `WEBRTC_P2P` first, using the WSS relay only as a fallback when direct P2P fails, and never persists relayed chunk bytes to disk/database.
2. **Custom Binary Protocol (`DriveWireCodec`)**:
   - All frame decoders validate payload lengths (`MAX_WIRE_FRAME_BYTES = 2 MiB`) and chunk bounds (`index < totalChunks`, `dataB64 <= 115,000` chars) before writing to disk, and verify final file SHA-256 before marking a transfer `COMPLETED`.
3. **Reporting Vulnerabilities**:
   - Report security issues privately to `esambadigouthamreddy@gmail.com`.
