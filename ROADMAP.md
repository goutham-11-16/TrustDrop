# TrustDrop Next-Updates Roadmap: Competitive Synthesis & Architecture

This roadmap synthesizes the strongest ideas from **`stan-ely/qrdrop`** and leading open-source P2P/QR file-sharing tools—while explicitly fixing their known drawbacks across **Backend**, **Web**, **Linux/Windows Desktop**, and **Android / Android TV**.

---

## 1. Competitor Analysis & How TrustDrop Covers Their Drawbacks

| Tool | Best Ideas to Adopt | Known Drawbacks | How TrustDrop Solves Them |
| --- | --- | --- | --- |
| **[stan-ely/qrdrop](https://github.com/stan-ely/qrdrop)** | • 32-byte ephemeral key in QR/URL fragment (`#key=...`) + HKDF + per-chunk **AES-GCM** encryption<br>• Terminal ASCII QR (`npx qrdrop send <file>`)<br>• Auto-zipping folders before P2P streaming | • CLI-only or ephemeral local UI; no persistent devices, contacts, or Android TV<br>• No offline push wake or resume across drops | • Keep TrustDrop's persistent devices/TV/contacts **plus** add `#k=<base64url>` QR-key E2EE + optional `npx trustdrop` CLI<br>• Streamed resume bitmaps (`DriveEngine`) |
| **[schollz/croc](https://github.com/schollz/croc)** | • Human-friendly room phrases (`42-amber-falcon-orbit`)<br>• Zero-knowledge E2EE relay (`cipherB64`)<br>• Built-in resume | • CLI-only; no Web/Android/TV UI or QR pairing | • **Already added in Backend (`7537932`) & Web (`358f3b0`)**: `roomPhrase` + `transfer:key-exchange` + `cipherB64` relay frames<br>• Next: wire `roomPhrase` & E2EE into Desktop and Android v1.1 |
| **LocalSend** | • Fast LAN UDP multicast + HTTP/1.1 streaming (already in `LocalSendLanEngine.kt`) | • LAN-only (fails across mobile data/internet)<br>• Both sides must install the app<br>• No mid-transfer resume | • Multi-transport fallback: **LAN → WebRTC P2P → WSS Relay**<br>• Guest Web client (`?quick=` / `?quick-send=`) needs zero install<br>• Chunked resume bitmaps |
| **PairDrop / Snapdrop** | • Zero-install browser pairing via short link/PIN | • Sender tab must stay open; no mobile background service or FCM wake<br>• Fails on strict symmetric NAT without relay<br>• No resume | • Android `TransferForegroundService` + FCM high-priority wake<br>• `coturn` + WSS relay fallback<br>• Sliding-window ACKs (`1 MiB` in-flight cap) |
| **FilePizza / ToffeeShare** | • Drag-and-drop instant shareable link & QR | • Large (2–10 GB) files crash browser RAM/Blob limits (especially Safari/iOS)<br>• No folder batching or offline queuing | • File System Access API (`showSaveFilePicker`) streaming to disk on desktop browsers<br>• Native `RandomAccessFile` streaming on Android/Desktop |

---

## 2. Distributed Rollout Plan (Next Updates)

### Update A — End-to-End Encrypted Relay + QR Key (`qrdrop` + `croc` Security Upgrade)
- **What**: Upgrade `wss://` fallback from TLS-only to **true zero-knowledge E2EE** (`X25519` or QR `#k=` 256-bit key → `HKDF-SHA256` → `AES-256-GCM` per chunk via `cipherB64` / `ivB64` / `authTagB64`, already accepted by `backend/src/ws/signaling.js`).
- **Targets**:
  - `web/`: Encrypt/decrypt chunks with WebCrypto `AES-GCM` using `transfer:key-exchange` or URL hash `#k=` (hash fragment is never sent to servers).
  - `desktop/` & `app/` (v1.1): Match the exact `X25519-AES-256-GCM` wire format so Web ↔ Phone ↔ TV ↔ Linux interoperate with E2EE on relay.

### Update B — Folder Auto-Zip & Streaming Browser Downloads (`qrdrop` + `FilePizza` Fix)
- **What**:
  - **Folder Drop**: Allow dropping/picking entire folders on Web, Linux, and Android; stream-zip on the fly (zero-compression ZIP store mode for speed) or batch-transfer with folder hierarchy preserved.
  - **Multi-GB Browser Streaming**: Use `window.showSaveFilePicker()` (`FileSystemWritableFileStream`) when supported in Chrome/Edge on Web so 2–10 GB incoming files stream straight to disk instead of buffering in RAM `Blob`s.

### Update C — `trustdrop` CLI (`npx trustdrop send / receive`) (`qrdrop` Workflow)
- **What**: Add a lightweight `cli/` package using the existing backend + WebSocket/WebRTC protocol:
  - `npx trustdrop send <file-or-folder>` → prints a terminal ASCII QR code, `roomPhrase`, and clickable `https://trustdrop-app-1116.web.app/?quick-send=...` link.
  - `npx trustdrop receive [roomPhrase]` → receives files directly in terminal from any Phone, Web, TV, or Linux TrustDrop client.

### Update D — Android & Desktop Parity (`app/` v1.1 + `desktop/` Snap Update)
- **Desktop (`desktop/`)**: Add `roomPhrase` input/display, Quick Send link generation, and `cipherB64` E2EE relay support.
- **Android / Android TV (`app/` v1.1 — after Play Store Closed Testing passes)**:
  - Add `android:autoVerify="true"` App Links for `https://trustdrop-app-1116.web.app/?quick=` & `?quick-send=` (and update `backend/src/createApp.js` `assetlinks.json` package name to `com.goutham.trustdrop`).
  - Add `roomPhrase` entry + Quick Send link sharing to Android `QuickTransferScreen.kt` and `TvScreens.kt`.
