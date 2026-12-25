# TrustDrop — Microsoft Store Submission Kit

Everything needed to publish **TrustDrop** on the Microsoft Store as a packaged **MSIX** (`x64`) app — no paid EV/OV code-signing certificate is required because Microsoft signs the MSIX automatically during Store ingestion.

---

## 1. Quick Release Steps

1. **Reserve the app name in Partner Center**
   - Sign in at [partner.microsoft.com/dashboard](https://partner.microsoft.com/dashboard) → *Windows and Xbox* → *New product* → *MSIX or PWA app*.
   - Reserve **`TrustDrop`**.
2. **Copy your exact Product Identity**
   - Go to *Product management* → *Product identity*.
   - Note these three exact strings:
     - `Package/Identity/Name` (e.g. `12345GouthamReddy.TrustDrop`)
     - `Package/Identity/Publisher` (e.g. `CN=XXXXXXXX-XXXX-XXXX-XXXX-XXXXXXXXXXXX`)
     - `Package/Properties/PublisherDisplayName` (e.g. `Goutham Reddy`)
3. **Deploy updated Privacy Policy**
   - Deploy `hosting/` to Firebase Hosting so `https://trustdrop-app-1116.web.app/privacy.html` includes the Windows disclosure added in this repo.
4. **Build the final Store-upload MSIX**
   ```powershell
   .\desktop\packaging\msix\build-msix.ps1 `
     -IdentityName "<Package/Identity/Name>" `
     -Publisher "<Package/Identity/Publisher>" `
     -PublisherDisplayName "<PublisherDisplayName>" `
     -Version "1.0.0.0"
   ```
   Output:
   `desktop\build\msix\TrustDrop-1.0.0.0-x64.msix` (upload this **unsigned** MSIX to Partner Center — Microsoft signs it on publish).
5. **Optional: Test sideload locally before uploading**
   ```powershell
   .\desktop\packaging\msix\build-msix.ps1 `
     -IdentityName "<Package/Identity/Name>" `
     -Publisher "<Package/Identity/Publisher>" `
     -PublisherDisplayName "<PublisherDisplayName>" `
     -Version "1.0.0.0" `
     -SkipGradleBuild `
     -SignForLocalTest
   ```
   In an Admin PowerShell window, trust `desktop\build\msix\TrustDrop-LocalTest.cer`, then double-click `TrustDrop-1.0.0.0-x64-sideload.msix` to verify install, launch, LAN discovery, file transfer, and uninstall.
6. **Optional: Run Windows App Certification Kit (WACK)**
   - Install the sideload MSIX and run Windows App Cert Kit from the Start Menu against the installed `TrustDrop` package to catch any issues before certification.
7. **Automate future releases in GitHub Actions**
   - Add GitHub repository variables (`Settings → Secrets and variables → Actions → Variables`):
     - `MSIX_IDENTITY_NAME`
     - `MSIX_PUBLISHER`
     - `MSIX_PUBLISHER_DISPLAY_NAME`
     - `MSIX_VERSION` (optional, defaults to `1.0.0.0`; increment for each Store update while keeping the 4th digit `0`)

---

## 2. Store Listing Copy (Copy-Paste Ready)

- **Product Name:** `TrustDrop`
- **Category:** `Utilities & tools`
- **Subcategory:** `File managers` (or `Productivity`)
- **Pricing:** `Free`
- **License Terms:** MIT License — `https://github.com/goutham-11-16/TrustDrop/blob/main/LICENSE`
- **Copyright & trademark info:** `Copyright (c) 2026 Goutham Reddy`
- **Privacy Policy URL:** `https://trustdrop-app-1116.web.app/privacy.html`
- **Website:** `https://github.com/goutham-11-16/TrustDrop`
- **Support Contact:** `esambadigouthamreddy@gmail.com`

### Short description (max 255 chars)
```text
Fast, trusted cross-device file sharing across Windows, Android, Android TV, Linux, and Web over local LAN or encrypted WebRTC P2P with SHA-256 verification.
```

### Description
```text
TrustDrop lets you send and receive files directly between your devices, household Android TV, and trusted contacts — no cloud storage required.

Whether you are moving photos from your phone to your PC, sharing videos with an Android TV, or sending folders to a coworker, TrustDrop automatically chooses the fastest reliable path: local Wi-Fi (LAN direct), encrypted peer-to-peer WebRTC DataChannels, or an end-to-end encrypted WebSocket relay fallback when direct connections are blocked.

KEY FEATURES
• Quick Transfer (No Sign-In Required): Drop files immediately using a one-time QR code, link, or room phrase — no account needed.
• Smart Multi-Transport Delivery: Uses fast local LAN discovery first, then encrypted WebRTC P2P with sliding-window flow control, with automatic E2EE relay fallback.
• End-to-End Integrity & Resume: Every completed transfer is verified with SHA-256 and supports pause/resume.
• Folder & Multi-File Sending: Drag and drop files or pick entire folders for streamlined transfers.
• Trusted Identity & Multi-Device Sync: Optional Google Sign-In or @username accounts with per-device Ed25519 keys, contacts, groups, and recovery options.
• Cross-Platform Ecosystem: Works seamlessly across Windows, Android, Android TV, Linux (Snap), and Web.
• Windows-Native Security: Optional sign-in credentials are protected locally with Windows DPAPI tied to your Windows user account.
• Privacy First: No ads, no selling user data, and transferred files are never permanently stored on central servers.
```

### Product features (bullet fields)
1. `Quick Transfer via QR code, link, or room phrase — no sign-in required`
2. `Fast local Wi-Fi (LAN) discovery and direct transfer`
3. `Encrypted WebRTC P2P DataChannels with E2EE relay fallback`
4. `Automatic SHA-256 integrity verification and pause/resume support`
5. `Cross-platform sharing across Windows, Android, Android TV, Linux, and Web`
6. `Optional account sync with Ed25519 device keys and trusted contacts/groups`
7. `Local Windows DPAPI protection for saved credentials`
8. `No ads and no permanent server storage of transferred files`

### Search terms / Keywords (max 7 terms, ≤30 chars each)
1. `file sharing`
2. `local transfer`
3. `airdrop alternative`
4. `p2p file transfer`
5. `lan send`
6. `webrtc transfer`
7. `cross platform share`

### What's new in 1.0.0
```text
Initial Microsoft Store release of TrustDrop for Windows (x64):
- Quick Transfer via QR code and shareable link without signing in
- Local LAN direct discovery & transfer plus encrypted WebRTC P2P
- End-to-end encrypted WebSocket relay fallback (X25519 + AES-GCM)
- SHA-256 verification, pause/resume, and folder auto-zip
- Optional trusted accounts, contacts, groups, and DPAPI credential storage
```

---

## 3. Store Listing Artwork Checklist

Generated in `desktop/packaging/store-listing/assets/`:

| Asset | Dimensions | Purpose | Status |
|---|---|---|---|
| `StoreIcon_300x300.png` | 300 × 300 | Store App Icon | Ready |
| `BoxArt_1080x1080.png` | 1080 × 1080 | 1:1 Box Art | Ready |
| `PosterArt_720x1080.png` | 720 × 1080 | 2:3 Poster Art | Ready |
| `HeroBanner_1920x1080.png` | 1920 × 1080 | 16:9 Promotional / Super Hero | Ready |

**Screenshots (Manual Step — capture 2 to 4 from the running Windows app):**
- Minimum required: **1 Desktop screenshot** (recommended: 3–4 landscape PNGs at `1366×768` or `1920×1080`, max 50 MB each).
- Suggested shots:
  1. Home / Quick Transfer QR screen
  2. Active Transfers / Progress screen
  3. Contacts / Devices screen
  4. Settings (showing LAN / Privacy / Windows options)
- Note: Existing `snap/gui/screenshot-*.png` images are portrait (`990×1244`); fresh Windows desktop captures will look much better on the Microsoft Store.

---

## 4. Restricted Capability Justification (`runFullTrust`)

Partner Center will prompt you to explain why the package declares **`runFullTrust`**. Paste this exact text:

> TrustDrop is a cross-platform Compose Multiplatform / JVM desktop application packaged with MSIX via Desktop Bridge. It requires `runFullTrust` to run its bundled JVM runtime and native WebRTC library (`webrtc-java`), bind local LAN sockets for peer discovery and direct file transfers (using `internetClientServer` and `privateNetworkClientServer`), protect optional user credentials via Windows DPAPI, open native Windows file dialogs, and support optional user-initiated Explorer/notification tray integration. The app does not require administrator elevation, contains no self-updater, and makes no unauthorized system modifications.

---

## 5. Notes for Certification (Reviewer Testing Instructions)

Paste into *Submission options → Notes for certification*:

> Thank you for reviewing TrustDrop.
>
> **How to test without creating an account:**
> 1. Launch TrustDrop.
> 2. Choose **Quick Transfer** (no sign-in or credentials required).
> 3. TrustDrop displays a one-time QR code / shareable transfer link. Opening the link in any browser (or the TrustDrop web app at https://trustdrop-app-1116.web.app/) lets you send and receive a test file immediately over LAN, WebRTC P2P, or encrypted relay.
>
> **Optional account features:**
> Sign-in (Google Sign-In via system browser or `@username`) is completely optional and is only used to sync a user's own devices and trusted contacts across Windows, Android, Android TV, Linux, and Web.
>
> **Windows Firewall prompt:**
> On first launch, Windows may display a standard firewall prompt because TrustDrop listens on local network ports to discover nearby devices on Wi-Fi/LAN. Users can decline and still transfer via encrypted WebRTC/relay.
>
> **Data & Privacy:**
> No ads, no tracking/analytics selling, no permanent server storage of transferred files. Privacy policy: https://trustdrop-app-1116.web.app/privacy.html

---

## 6. Age Rating & Properties Quick Answers

- **IARC Age Rating:**
  - Violence / Sexual content / Language / Gambling / Substances: **No**
  - Users interact / exchange content online: **Yes** (users can voluntarily share files with contacts or via one-time QR/links; no public feeds, discovery marketplace, or unmoderated social rooms)
  - Shares user's current physical location: **No**
  - Allows purchasing digital goods: **No**
- **Hardware requirements:**
  - Minimum RAM: 4 GB (Recommended: 8 GB)
  - Architecture: x64 (`Windows 10 version 1809 / build 17763` or later, Windows 11 supported)
  - Touch/Mouse/Keyboard: Keyboard & Mouse supported
- **System features:**
  - Contains no ads
  - Optional Internet connection required for relay/remote P2P/account sync (LAN transfers work on local Wi-Fi)

---

## 7. Pre-Submission Checklist

- [ ] Name `TrustDrop` reserved in Microsoft Partner Center
- [ ] `https://trustdrop-app-1116.web.app/privacy.html` redeployed with updated Windows disclosure (`hosting/privacy.html`)
- [ ] Built `TrustDrop-<version>-x64.msix` using exact Partner Center `IdentityName`, `Publisher`, and `PublisherDisplayName`
- [ ] Tested sideload install, launch, Quick Transfer, file send/receive, tray icon, and clean uninstall
- [ ] Uploaded 1–4 fresh Windows desktop screenshots (`≥1366×768`) + generated artwork from `desktop/packaging/store-listing/assets/`
- [ ] Pasted `runFullTrust` justification & certification notes
- [ ] Completed IARC age rating questionnaire
- [ ] Submitted to certification
