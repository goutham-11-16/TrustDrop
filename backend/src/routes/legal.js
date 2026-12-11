import crypto from 'node:crypto';
import express from 'express';
import { hashToken, normalizeRecoveryKey, normalizeUsername } from '../security/crypto.js';
import { executeUserDataDeletion } from './deletionHelper.js';

function escapeHtml(str) {
  return String(str || '')
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

function renderLegalPage({ title, heading, subtitle, bodyHtml }) {
  return `<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8" />
  <meta name="viewport" content="width=device-width,initial-scale=1" />
  <title>${escapeHtml(title)} · TrustDrop</title>
  <style>
    :root { color-scheme: dark; }
    body {
      margin: 0; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif;
      background: #0b101b; color: #e5ecf8; line-height: 1.6;
    }
    .wrap { max-width: 780px; margin: 0 auto; padding: 36px 20px 64px; }
    .card {
      background: rgba(255,255,255,0.05); border: 1px solid rgba(255,255,255,0.12);
      border-radius: 18px; padding: 24px; margin-top: 18px;
    }
    h1 { margin: 0 0 6px; font-size: 28px; color: #ffffff; }
    h2 { margin: 20px 0 8px; font-size: 18px; color: #9db6e6; }
    p, li { color: #c7d4eb; font-size: 15px; }
    a { color: #8fb0f0; }
    label { display: block; font-weight: 600; margin-top: 14px; font-size: 14px; color: #dbe6fa; }
    input, select, textarea {
      width: 100%; box-sizing: border-box; margin-top: 6px; padding: 11px 12px;
      border-radius: 10px; border: 1px solid rgba(255,255,255,0.2);
      background: #121a2a; color: #fff; font-size: 14px;
    }
    button {
      margin-top: 18px; padding: 12px 20px; border-radius: 999px; border: 0;
      background: #485982; color: #fff; font-weight: 700; font-size: 15px; cursor: pointer;
    }
    .nav { display: flex; gap: 16px; font-size: 14px; margin-bottom: 18px; }
    .alert { padding: 12px 14px; border-radius: 10px; margin-bottom: 14px; font-weight: 600; }
    .ok { background: rgba(34,197,94,0.15); border: 1px solid rgba(34,197,94,0.4); color: #86efac; }
    .err { background: rgba(239,68,68,0.15); border: 1px solid rgba(239,68,68,0.4); color: #fca5a5; }
  </style>
</head>
<body>
  <div class="wrap">
    <div class="nav">
      <a href="/privacy">Privacy Policy</a>
      <a href="/terms">Terms &amp; Conditions</a>
      <a href="/delete-account">Delete Data / Account</a>
    </div>
    <h1>${escapeHtml(heading)}</h1>
    <p>${escapeHtml(subtitle)}</p>
    <div class="card">${bodyHtml}</div>
  </div>
</body>
</html>`;
}

export function createLegalRouter({ db, hub }) {
  const router = express.Router();

  router.get('/privacy', (_req, res) => {
    res.type('html').send(
      renderLegalPage({
        title: 'Privacy Policy',
        heading: 'TrustDrop Privacy Policy',
        subtitle: 'Effective Date: December 11, 2026',
        bodyHtml: `
          <h2>1. Zero File Content Storage</h2>
          <p>TrustDrop transfers files directly over Local Wi-Fi (HTTP streaming), encrypted WebRTC DataChannels, or transient real-time relay frames when direct paths are unavailable. TrustDrop servers do not store, inspect, or index the contents of your transferred files.</p>
          <h2>2. Account &amp; Device Information We Process</h2>
          <ul>
            <li><strong>Identity:</strong> Your chosen @username, display name, permanent user ID, and invite code.</li>
            <li><strong>Device Cryptography:</strong> Device name, platform type (Phone / Android TV), and public Ed25519 / Passkey public keys (private keys stay hardware-sealed on your device).</li>
            <li><strong>Optional Recovery &amp; Push:</strong> One-way SHA-256 hash of your Recovery Key and your optional Firebase Cloud Messaging (FCM) push token for closed-app delivery notifications.</li>
            <li><strong>Transfer Metadata:</strong> File name, byte size, SHA-256 checksum, path type, and timestamp shown in your history log.</li>
          </ul>
          <h2>3. Permissions Explained</h2>
          <ul>
            <li><strong>Camera:</strong> Used solely to scan QR codes for trusted peers, Quick Transfer, TV pairing, or device recovery.</li>
            <li><strong>Notifications &amp; Foreground Data Sync:</strong> Used for incoming transfer requests, live progress, and optional Always Ready background availability.</li>
            <li><strong>Wi-Fi / Multicast:</strong> Used solely to discover your local TrustDrop devices on the same Wi-Fi LAN.</li>
          </ul>
          <h2>4. Data Deletion &amp; 30-Day Grace Period</h2>
          <p>You can clear transfer history immediately or request permanent account deletion inside the app under <strong>Settings &rarr; Legal, Privacy &amp; Data &rarr; Request Data / Account Deletion</strong> or via the web form at <a href="/delete-account">/delete-account</a>.</p>
          <p>Full account deletion enters a <strong>30-day grace period</strong> before permanent erasure. If you sign back in within those 30 days, the deletion request is automatically terminated and all your data remains intact.</p>
        `,
      }),
    );
  });

  router.get('/terms', (_req, res) => {
    res.type('html').send(
      renderLegalPage({
        title: 'Terms & Conditions',
        heading: 'TrustDrop Terms & Conditions',
        subtitle: 'Effective Date: December 11, 2026',
        bodyHtml: `
          <h2>1. Acceptance of Terms</h2>
          <p>By creating or restoring a TrustDrop account, you agree to these Terms &amp; Conditions. If you do not agree, do not use the service.</p>
          <h2>2. Acceptable Use</h2>
          <p>You are solely responsible for the files you transmit and receive via TrustDrop. You agree not to transmit malware, unlawful material, infringing content without authorization, or perform automated denial-of-service or enumeration against TrustDrop servers.</p>
          <h2>3. Device Keys &amp; Recovery</h2>
          <p>Your account identity is protected by on-device cryptographic keys. Please store your Recovery Key, Passkey, or link a secondary trusted device so you can restore access if you uninstall the application.</p>
          <h2>4. Availability &amp; Disclaimer</h2>
          <p>TrustDrop is provided "as is" without warranties of uninterrupted availability. File delivery reliability on local networks depends on your router and OS power-saving settings.</p>
          <h2>5. Account Termination</h2>
          <p>You may delete your account and associated server metadata at any time in Settings or at <a href="/delete-account">/delete-account</a>. We may suspend accounts that abuse rate limits or violate these Terms.</p>
        `,
      }),
    );
  });

  router.get('/delete-account', (_req, res) => {
    res.type('html').send(
      renderLegalPage({
        title: 'Data & Account Deletion',
        heading: 'Request Data or Account Deletion',
        subtitle: 'Submit this form using your @username and Recovery Key, or delete directly inside the TrustDrop Android app (Settings → Request Data / Account Deletion).',
        bodyHtml: `
          <form method="POST" action="/api/v1/public/delete-request">
            <label for="usernameOrHandle">@username or Invite Code</label>
            <input id="usernameOrHandle" name="usernameOrHandle" required placeholder="@username" />

            <label for="recoveryKey">Recovery Key (TD-REC-...)</label>
            <input id="recoveryKey" name="recoveryKey" required placeholder="TD-REC-XXXX-XXXX-..." />

            <label for="scope">What should be deleted?</label>
            <select id="scope" name="scope">
              <option value="FULL_ACCOUNT">Delete Entire TrustDrop Account &amp; All Server Data</option>
              <option value="HISTORY_ONLY">Delete Only Transfer History &amp; Notifications (Keep Account)</option>
            </select>

            <label for="reason">Reason (optional)</label>
            <input id="reason" name="reason" placeholder="No longer using app / Privacy / Other" />

            <label for="feedback">Additional Details (optional)</label>
            <textarea id="feedback" name="feedback" rows="3" placeholder="Optional feedback"></textarea>

            <button type="submit">Submit Deletion Request</button>
          </form>
        `,
      }),
    );
  });

  router.post('/api/v1/public/delete-request', express.urlencoded({ extended: false }), async (req, res, next) => {
    const wantsJson = req.is('application/json') || req.headers.accept?.includes('application/json');
    try {
      const usernameOrHandle = String(req.body?.usernameOrHandle || '').trim();
      const recoveryKey = String(req.body?.recoveryKey || '').trim();
      const scope = req.body?.scope === 'HISTORY_ONLY' ? 'HISTORY_ONLY' : 'FULL_ACCOUNT';

      const normKey = normalizeRecoveryKey(recoveryKey);
      const normUser = normalizeUsername(usernameOrHandle);
      const user = await db.get(
        'SELECT user_id, username, recovery_key_hash FROM users WHERE username_lower = $1 OR invite_code = $2',
        [normUser, usernameOrHandle.toUpperCase()],
      );

      let verified = false;
      if (user?.recovery_key_hash && normKey) {
        const stored = Buffer.from(user.recovery_key_hash, 'hex');
        const supplied = Buffer.from(hashToken(normKey), 'hex');
        verified = stored.length === supplied.length && crypto.timingSafeEqual(stored, supplied);
      }
      if (!verified) {
        if (wantsJson) {
          return res.status(401).json({ error: 'Invalid @username or Recovery Key' });
        }
        return res.status(401).type('html').send(
          renderLegalPage({
            title: 'Deletion Request Failed',
            heading: 'Verification Failed',
            subtitle: 'Could not verify account ownership.',
            bodyHtml: `<div class="alert err">Invalid @username or Recovery Key. Double-check your Recovery Key or delete directly inside Settings in the TrustDrop app.</div><p><a href="/delete-account">&larr; Back to form</a></p>`,
          }),
        );
      }

      const result = await executeUserDataDeletion({
        db,
        hub,
        userId: user.user_id,
        scope,
      });

      if (wantsJson) {
        return res.json(result);
      }
      return res.type('html').send(
        renderLegalPage({
          title: result.scheduledForPermanentDeletion ? 'Deletion Scheduled (30 Days)' : 'Deletion Completed',
          heading: result.scheduledForPermanentDeletion
            ? 'Account Scheduled for Deletion in 30 Days'
            : 'Deletion Request Processed',
          subtitle: `Reference ID: ${result.requestId}`,
          bodyHtml: `<div class="alert ok">${
            result.scheduledForPermanentDeletion
              ? `Account ${escapeHtml(user.username)} has been signed out and scheduled for permanent deletion on <strong>${escapeHtml((result.deletionScheduledFor || '').slice(0, 10))}</strong> (30-day grace period). If you log back in before that date, the deletion request is automatically terminated and all your data stays intact.`
              : `Cleared ${result.deletedHistoryCount} transfer history record(s) and ${result.deletedNotificationCount} notification(s) for ${escapeHtml(user.username)}.`
          }</div><p>Processed at: ${escapeHtml(result.processedAt)}</p>`,
        }),
      );
    } catch (err) {
      next(err);
    }
  });

  return router;
}
