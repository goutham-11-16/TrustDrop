# TrustDrop — Development Roadmap

**Version:** 1.0  
**Project Status:** Planning  
**Development Strategy:** Incremental development using PairDrop as the selected transfer foundation.

## Development Goal

Build a reliable file-sharing application where users can share files with trusted people and their registered devices.

The project will be developed in stages. Each stage must be tested before moving to the next.

## Phase 0 — Project Preparation

### Tasks

- [ ] Create GitHub repository.
- [ ] Fork PairDrop.
- [ ] Clone the fork locally.
- [ ] Add upstream remote.
- [ ] Review GPL-3.0 licence.
- [ ] Read repository documentation.
- [ ] Inspect project architecture.
- [ ] Identify transfer-related source files.
- [ ] Run the original project.
- [ ] Test file transfer between two devices.
- [ ] Record limitations and integration requirements.

### Completion Criteria

- Original PairDrop project runs successfully.
- Baseline transfer works.
- Licence obligations are documented.
- Integration plan is approved.

## Phase 1 — Product Design and UI Foundation

### Tasks

- [ ] Finalise app name and logo.
- [ ] Finalise colour palette.
- [ ] Define typography and spacing.
- [ ] Create light theme.
- [ ] Create dark theme.
- [ ] Create reusable UI components.
- [ ] Create navigation architecture.
- [ ] Build splash screen.
- [ ] Build onboarding screens.
- [ ] Build home screen.
- [ ] Build profile screen.
- [ ] Build settings screen.

### Completion Criteria

- Navigation works.
- Themes switch correctly.
- UI components are reusable.
- Screens follow the same design system.

## Phase 2 — User Identity and Authentication

### Tasks

- [ ] Implement account registration.
- [ ] Implement authentication.
- [ ] Generate random usernames.
- [ ] Validate username uniqueness.
- [ ] Implement username editing.
- [ ] Implement permanent User ID.
- [ ] Implement account sessions.
- [ ] Implement account recovery strategy.

### Completion Criteria

- Users can register.
- Unique usernames are generated.
- Users can edit usernames.
- Existing relationships survive username changes.

## Phase 3 — Device Registration

### Tasks

- [ ] Generate unique Device ID.
- [ ] Generate device cryptographic identity.
- [ ] Store private keys securely.
- [ ] Register device with backend.
- [ ] Display registered devices.
- [ ] Rename devices.
- [ ] Remove devices.
- [ ] Revoke device access.
- [ ] Track device availability.

### Completion Criteria

- One account can register multiple devices.
- Devices have independent identities.
- Revoked devices cannot authenticate.

## Phase 4 — Contacts and Trust Management

### Tasks

- [ ] Implement username search.
- [ ] Generate personal QR code.
- [ ] Implement QR scanning.
- [ ] Implement invitation links or codes.
- [ ] Implement friend requests.
- [ ] Accept and reject requests.
- [ ] Display contacts.
- [ ] Add custom contact nicknames.
- [ ] Implement block and remove actions.
- [ ] Implement transfer permissions.

### Completion Criteria

- Two users can establish a trusted relationship.
- Contacts remain available after restart.
- Custom nicknames are private to the owner.
- Users can revoke trust.

## Phase 5 — PairDrop Transfer Integration

### Tasks

- [ ] Identify the transfer engine.
- [ ] Identify signalling requirements.
- [ ] Integrate the transfer implementation.
- [ ] Connect TrustDrop identities to transfer sessions.
- [ ] Implement recipient selection.
- [ ] Implement device selection.
- [ ] Implement file selection.
- [ ] Implement incoming transfer requests.
- [ ] Implement transfer progress.
- [ ] Implement cancel and pause where supported.
- [ ] Implement integrity verification.
- [ ] Test local network transfer.
- [ ] Test internet-based transfer.
- [ ] Test TURN fallback.

### Completion Criteria

- Trusted contacts can send files.
- Correct receiving devices are selected.
- Transfer permissions are enforced.
- Files are verified after transfer.
- Transfer failures are clearly reported.

## Phase 6 — Groups

### Tasks

- [ ] Create groups.
- [ ] Rename groups.
- [ ] Set group images.
- [ ] Add members.
- [ ] Remove members.
- [ ] Implement group roles.
- [ ] Display member availability.
- [ ] Select group recipients.
- [ ] Implement group file sharing.

### Completion Criteria

- Users can create and manage groups.
- Group sharing works.
- Individual contact and device permissions remain enforced.

## Phase 7 — Transfer Management

### Tasks

- [ ] Build active transfers screen.
- [ ] Build transfer history.
- [ ] Show transfer speed.
- [ ] Show estimated time where available.
- [ ] Implement resumable transfer where supported.
- [ ] Implement notifications.
- [ ] Handle network interruptions.
- [ ] Handle insufficient storage.
- [ ] Test large files.

### Completion Criteria

- Transfer status is reliable.
- Failures are recoverable where possible.
- Large files do not cause excessive memory usage.

## Phase 8 — Android TV Support

### Tasks

- [ ] Create TV-specific navigation.
- [ ] Implement D-pad focus handling.
- [ ] Implement QR-based pairing.
- [ ] Display trusted contacts.
- [ ] Display available devices.
- [ ] Implement receiving interface.
- [ ] Implement TV file selection where appropriate.
- [ ] Test background receiving.
- [ ] Test with physical Android TV devices.

### Completion Criteria

- TV can register as a device.
- TV can receive files from trusted users.
- TV interface works with a remote.
- Receiving behaviour is tested on real hardware.

## Phase 9 — Offline Delivery (Optional)

### Tasks

- [ ] Design encrypted cloud inbox.
- [ ] Define file retention rules.
- [ ] Define storage limits.
- [ ] Implement upload and queueing.
- [ ] Notify offline receiver.
- [ ] Implement download.
- [ ] Delete expired or delivered copies.
- [ ] Test encryption and access control.

### Completion Criteria

- Offline delivery works within defined limits.
- Unauthorised users cannot access queued files.
- Storage and bandwidth costs are measurable.

## Phase 10 — Testing and Security Review

### Tasks

- [ ] Unit tests.
- [ ] Integration tests.
- [ ] UI tests.
- [ ] Multi-device tests.
- [ ] Network interruption tests.
- [ ] Large-file tests.
- [ ] Permission tests.
- [ ] Device revocation tests.
- [ ] Authentication tests.
- [ ] File integrity tests.
- [ ] Security review.
- [ ] Licence compliance review.

### Completion Criteria

- Critical workflows pass.
- Security-sensitive operations are tested.
- No known critical release-blocking issues remain.

## Phase 11 — Release Preparation

### Tasks

- [ ] Prepare application icon.
- [ ] Prepare screenshots.
- [ ] Prepare privacy policy.
- [ ] Prepare terms of service.
- [ ] Prepare licence notices.
- [ ] Configure production backend.
- [ ] Configure TURN infrastructure.
- [ ] Prepare release build.
- [ ] Conduct beta testing.
- [ ] Fix reported issues.
- [ ] Publish initial release.

### Completion Criteria

- Release build is stable.
- Required legal and privacy information is available.
- Backend monitoring is operational.
- Beta feedback has been addressed.

## Suggested Milestones

| Milestone | Deliverable |
|---|---|
| M1 | PairDrop baseline running |
| M2 | TrustDrop UI foundation |
| M3 | Account and username system |
| M4 | Multi-device registration |
| M5 | Trusted contacts |
| M6 | Working file transfers |
| M7 | Groups |
| M8 | Transfer history and notifications |
| M9 | Android TV support |
| M10 | Testing and first release |

## Development Priority

**Priority 1 — Must have**
- User identity.
- Device registration.
- Contacts.
- File transfer.
- Permissions.
- Light/dark theme.

**Priority 2 — Important**
- Groups.
- Transfer history.
- QR invitations.
- Notifications.
- Large-file reliability.

**Priority 3 — Future**
- Android TV.
- Offline cloud inbox.
- Desktop clients.
- Advanced transfer management.

## Development Rules

1. Do not rewrite working transfer technology without a clear reason.
2. Audit PairDrop before changing its architecture.
3. Commit each working feature separately.
4. Keep documentation updated.
5. Test every major feature on real devices.
6. Do not store private keys in ordinary application preferences.
7. Do not treat online status as proof of identity.
8. Do not promise unlimited transfers without defining infrastructure limits.
9. Keep the application modular.
10. Complete and test one milestone before moving to the next.

## Initial Development Target

The first demonstrable version should allow:

- Two users to create accounts.
- Automatic username generation.
- Username editing.
- Adding each other as contacts.
- Registering multiple devices.
- Selecting a trusted recipient.
- Sending a file.
- Receiving the file.
- Viewing transfer progress.
- Switching between light and dark themes.

This will be the first TrustDrop MVP.
---

## Phase 12 — TrustDrop Next-Updates Roadmap: Competitive Synthesis & Architecture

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
