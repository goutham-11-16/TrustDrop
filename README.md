# TrustDrop

**Trusted cross-device file sharing across Android, Android TV, Linux, Windows, and Web.**

Share files directly between your own devices, household Android TV, and trusted contacts over local Wi-Fi (LAN) or encrypted peer-to-peer WebRTC DataChannels with SHA-256 verification and real-time progress.

- **Web App**: https://trustdrop-app-1116.web.app/
- **Linux (Snap Store)**: https://snapcraft.io/trustdrop
- **Privacy Policy**: https://trustdrop-app-1116.web.app/privacy.html
- **Benchmarks**: [BENCHMARKS.md](./BENCHMARKS.md)
- **Security & Threat Model**: [SECURITY.md](./SECURITY.md)
- **Roadmap**: [ROADMAP.md](./ROADMAP.md)
- **License**: [MIT](./LICENSE)

---

## Install & Use

### Linux Desktop (Snap)
```bash
sudo snap install trustdrop
```
Available on the Snap Store: https://snapcraft.io/trustdrop

### Web Browser
Open **https://trustdrop-app-1116.web.app/** on any desktop or mobile browser—no installation required.

### Android & Android TV
Built with Kotlin & Jetpack Compose (`app/`), including a dedicated Leanback TV UI (`TvMainActivity`). *(Currently in Google Play Closed Testing.)*

---

## Features

- **Quick Transfer (No Sign-In Needed)**: Drop files immediately using a one-time QR code or link.
- **Smart Multi-Transport Delivery**:
  1. **Local LAN** (fast local Wi-Fi discovery & HTTP transfer)
  2. **Encrypted WebRTC P2P** (DataChannel with sliding-window flow control so sender and receiver progress stay synchronized)
  3. **WebSocket Relay Fallback** (automatic fallback when direct P2P is blocked by NAT/firewalls)
- **End-to-End Integrity**: Every completed transfer is verified with **SHA-256** and supports pause/resume.
- **Trusted Identity & Multi-Device Sync**:
  - Sign in with Google (Firebase Auth), create an `@username` account, or restore via **Recovery Key**, **Passkey**, or **Device-Link QR**.
  - Each device holds its own Ed25519 cryptographic keypair; transfers target specific devices or paired contacts.
- **Android TV & Household Sharing**:
  - Dedicated TV dashboard with **Quick Receive QR**, **Send to Device**, **TV History**, and **Share TV Access QR** so family members can drop files directly to the TV.
- **Security & Privacy**:
  - Files transfer directly peer-to-peer (or ephemerally in transit over WSS relay) and are never permanently stored on central servers.
  - All signaling and API traffic uses HTTPS/WSS.

---

## Repository Structure

```text
TrustDROP/
├── app/        # Android Phone & Android TV app (Kotlin, Jetpack Compose, WebRTC, FCM)
├── desktop/    # Linux & Windows desktop app (Compose Multiplatform)
├── web/        # Web client (React, Vite, TypeScript, WebRTC)
├── backend/    # REST API + WebSocket signaling server (Node.js, Express, PostgreSQL/SQLite)
├── snap/       # Snapcraft packaging for Linux
├── hosting/    # Static Firebase Hosting pages (desktop sign-in, privacy policy)
└── LICENSE     # MIT License
```

---

## Development & Testing

### Android & Android TV (`app/`)
```bash
./gradlew :app:testDebugUnitTest --no-daemon
./gradlew :app:assembleDebug --no-daemon
```

### Desktop (`desktop/`)
```bash
./gradlew :desktop:test --no-daemon
./gradlew :desktop:run --no-daemon
```

### Web (`web/`)
```bash
cd web
npm install
npm test
npm run dev      # http://localhost:5173
npm run build    # outputs to web/dist
```

### Backend (`backend/`)
```bash
cd backend
npm install
npm run test:all
npm start
```

---

## License

This project is licensed under the **MIT License** — see [LICENSE](./LICENSE) for details.
