import React, { useEffect, useState } from 'react';
import {
  ArrowLeft,
  ArrowRight,
  Bolt,
  CheckCircle2,
  KeyRound,
  Laptop,
  QrCode,
  RefreshCw,
  ShieldCheck,
  Sparkles,
  Upload,
} from 'lucide-react';
import { useTrustDrop } from '../state/TrustDropContext';
import { GlassCard, MeshBackground, PillSegmentedControl, TrustDropLogo } from '../components/CommonUi';
import { QrCodeBox } from '../components/QrComponents';

interface OnboardingProps {
  onOpenGuestQuickTransfer: (mode: 'send' | 'receive') => void;
}

export const OnboardingScreen: React.FC<OnboardingProps> = ({ onOpenGuestQuickTransfer }) => {
  const {
    busyAuth,
    suggestUsername,
    checkUsername,
    registerAccount,
    signInWithGoogle,
    recoverWithKey,
    startDeviceLink,
    cancelDeviceLink,
    deviceLinkInfo,
    deviceLinkError,
    signInWithPasskey,
    registerPasskey,
    showToast,
  } = useTrustDrop();

  // 0 = Welcome (with Web Quick Transfer spotlight), 1 = Create Identity, 2 = Device Name, 3 = Passkey Optional, 4 = Restore
  const [page, setPage] = useState<number>(0);
  const [restoreTab, setRestoreTab] = useState<number>(0);

  const [username, setUsername] = useState('@swift_lynx_101');
  const [displayName, setDisplayName] = useState('TrustDrop User');
  const [deviceName, setDeviceName] = useState('Web Browser');
  const [usernameStatus, setUsernameStatus] = useState<{ valid: boolean; available: boolean; reason?: string }>({
    valid: true,
    available: true,
  });

  // Restore inputs
  const [recHandle, setRecHandle] = useState('');
  const [recKey, setRecKey] = useState('');
  const [passkeyHandle, setPasskeyHandle] = useState('');
  const [errorMsg, setErrorMsg] = useState<string | null>(null);

  useEffect(() => {
    suggestUsername()
      .then((u) => setUsername(u))
      .catch(() => {});
  }, [suggestUsername]);

  useEffect(() => {
    let alive = true;
    const handle = window.setTimeout(() => {
      checkUsername(username)
        .then((res) => {
          if (alive) setUsernameStatus(res);
        })
        .catch(() => {});
    }, 260);
    return () => {
      alive = false;
      window.clearTimeout(handle);
    };
  }, [username, checkUsername]);

  const handleGoogleSignIn = async () => {
    setErrorMsg(null);
    try {
      await signInWithGoogle(deviceName);
    } catch (err) {
      setErrorMsg((err as Error).message || 'Google Sign-In failed');
    }
  };

  const handleCreateFinish = async () => {
    setErrorMsg(null);
    try {
      await registerAccount(username, displayName.trim() || 'TrustDrop User', deviceName);
      setPage(3);
    } catch (err) {
      setErrorMsg((err as Error).message || 'Registration failed');
    }
  };

  const handleRecoverKey = async () => {
    setErrorMsg(null);
    try {
      await recoverWithKey(recHandle.trim(), recKey.trim(), deviceName);
    } catch (err) {
      setErrorMsg((err as Error).message || 'Recovery failed');
    }
  };

  const handleRecKeyInput = (raw: string) => {
    const trimmed = raw.trim();
    if (trimmed.startsWith('trustdrop://recover?')) {
      try {
        const parsed = new URL(trimmed);
        const qrUser = parsed.searchParams.get('username')?.trim();
        const qrKey = parsed.searchParams.get('key')?.trim();
        if (qrUser && !recHandle.trim()) setRecHandle(qrUser);
        if (qrKey) {
          setRecKey(qrKey);
          return;
        }
      } catch {
        // fallback to raw input
      }
    }
    setRecKey(raw);
  };

  const handlePasskeySignIn = async () => {
    setErrorMsg(null);
    try {
      await signInWithPasskey(passkeyHandle.trim() || undefined, deviceName);
    } catch (err) {
      setErrorMsg((err as Error).message || 'Passkey sign-in failed');
    }
  };

  return (
    <div style={{ minHeight: '100vh', position: 'relative', display: 'flex', justifyContent: 'center', padding: '24px 18px 48px' }}>
      <MeshBackground />
      <div style={{ width: '100%', maxWidth: 560, position: 'relative', zIndex: 2, display: 'flex', flexDirection: 'column', gap: 16 }}>
        {/* Header */}
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', paddingTop: 6 }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
            <TrustDropLogo size={46} />
            <div>
              <div style={{ fontWeight: 800, fontSize: 20, letterSpacing: '-0.02em' }}>TrustDrop</div>
              <div style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>
                Web · Instant & Trusted File Sharing
              </div>
            </div>
          </div>
          {page > 0 && (
            <button
              type="button"
              className="td-btn-secondary"
              style={{ padding: '8px 14px' }}
              onClick={() => {
                cancelDeviceLink();
                setErrorMsg(null);
                setPage(page === 4 ? 0 : page - 1);
              }}
            >
              <ArrowLeft size={15} /> Back
            </button>
          )}
        </div>

        {errorMsg && (
          <div
            style={{
              padding: '12px 14px',
              borderRadius: 14,
              background: 'rgba(239, 68, 68, 0.14)',
              border: '1px solid rgba(239, 68, 68, 0.35)',
              color: '#EF4444',
              fontSize: 13,
              fontWeight: 600,
            }}
          >
            {errorMsg}
          </div>
        )}

        {/* PAGE 0: WELCOME + WEB QUICK TRANSFER SPOTLIGHT */}
        {page === 0 && (
          <>
            {/* Highlighted Quick Transfer Card for New / Logged-Out Users */}
            <GlassCard
              style={{
                background: 'linear-gradient(145deg, rgba(72, 89, 130, 0.36), rgba(20, 22, 28, 0.82))',
                border: '1px solid rgba(123, 144, 194, 0.55)',
              }}
            >
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10, marginBottom: 10 }}>
                <span
                  style={{
                    display: 'inline-flex',
                    alignItems: 'center',
                    gap: 6,
                    fontSize: 11,
                    fontWeight: 700,
                    padding: '4px 10px',
                    borderRadius: 999,
                    background: 'rgba(123, 144, 194, 0.22)',
                    color: '#A5B8E8',
                    textTransform: 'uppercase',
                    letterSpacing: '0.04em',
                  }}
                >
                  <Bolt size={13} />
                  No Sign-In Needed · Quick Transfer
                </span>
              </div>
              <h2 style={{ margin: '0 0 6px', fontSize: 22, fontWeight: 800, letterSpacing: '-0.02em' }}>
                Send or receive files in seconds
              </h2>
              <p style={{ margin: '0 0 16px', fontSize: 13.5, color: 'var(--td-text-muted)', lineHeight: 1.5 }}>
                Drop a file right away using a one-time QR code or link — encrypted peer-to-peer with SHA-256 verification.
              </p>
              <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
                <button
                  type="button"
                  className="td-btn-primary"
                  style={{ padding: '13px 16px' }}
                  onClick={() => onOpenGuestQuickTransfer('send')}
                >
                  <Upload size={16} /> Send Files
                </button>
                <button
                  type="button"
                  className="td-btn-secondary"
                  style={{ padding: '13px 16px' }}
                  onClick={() => onOpenGuestQuickTransfer('receive')}
                >
                  <QrCode size={16} /> Receive (QR)
                </button>
              </div>
            </GlassCard>

            {/* Sign in / Create / Restore Card */}
            <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
              <div style={{ fontSize: 12, fontWeight: 700, color: 'var(--td-accent-soft)', textTransform: 'uppercase', letterSpacing: '0.05em' }}>
                Trusted Account & Own Devices
              </div>
              <div style={{ fontSize: 14, color: 'var(--td-text-muted)', lineHeight: 1.45 }}>
                Sign in with the same Google account used on your Android phone so your devices automatically trust each other without pairing every time.
              </div>

              <button
                type="button"
                className="td-btn-primary"
                disabled={busyAuth}
                onClick={handleGoogleSignIn}
                style={{ width: '100%', padding: '13px 18px' }}
              >
                <Sparkles size={16} />
                {busyAuth ? 'Signing in...' : 'Sign in with Google'}
              </button>

              <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 10 }}>
                <button type="button" className="td-btn-secondary" onClick={() => setPage(1)}>
                  Create Account <ArrowRight size={15} />
                </button>
                <button
                  type="button"
                  className="td-btn-secondary"
                  onClick={() => {
                    setErrorMsg(null);
                    setPage(4);
                  }}
                >
                  <KeyRound size={15} /> Restore Account
                </button>
              </div>
            </GlassCard>
          </>
        )}

        {/* PAGE 1: IDENTITY */}
        {page === 1 && (
          <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
            <h2 style={{ margin: 0, fontSize: 20, fontWeight: 800 }}>Choose your @username</h2>
            <p style={{ margin: 0, fontSize: 13, color: 'var(--td-text-muted)' }}>
              Your permanent user ID stays intact even if you change your username later.
            </p>

            <div>
              <label style={{ fontSize: 12, fontWeight: 600, color: 'var(--td-text-muted)', display: 'block', marginBottom: 6 }}>
                Username
              </label>
              <div style={{ display: 'flex', gap: 8, alignItems: 'center' }}>
                <div style={{ position: 'relative', flex: 1 }}>
                  <span style={{ position: 'absolute', left: 14, top: '50%', transform: 'translateY(-50%)', fontWeight: 700, color: 'var(--td-accent-soft)' }}>
                    @
                  </span>
                  <input
                    className="td-input"
                    style={{ paddingLeft: 30 }}
                    value={username.replace(/^@+/, '')}
                    onChange={(e) => setUsername(`@${e.target.value.replace(/@/g, '').trimStart().slice(0, 23)}`)}
                    placeholder="swift_lynx_101"
                  />
                </div>
                <button
                  type="button"
                  className="td-btn-secondary"
                  onClick={() => suggestUsername().then(setUsername).catch(() => {})}
                  title="Generate random username"
                >
                  <RefreshCw size={15} />
                </button>
              </div>
              <div style={{ fontSize: 12, marginTop: 6, color: usernameStatus.valid && usernameStatus.available ? 'var(--td-online)' : 'var(--td-error)' }}>
                {usernameStatus.valid && usernameStatus.available
                  ? 'Username available'
                  : usernameStatus.reason || 'Unavailable or invalid username'}
              </div>
            </div>

            <div>
              <label style={{ fontSize: 12, fontWeight: 600, color: 'var(--td-text-muted)', display: 'block', marginBottom: 6 }}>
                Display Name
              </label>
              <input
                className="td-input"
                value={displayName}
                onChange={(e) => setDisplayName(e.target.value.slice(0, 32))}
                placeholder="Your name"
              />
            </div>

            <button
              type="button"
              className="td-btn-primary"
              disabled={!usernameStatus.valid || !usernameStatus.available || !displayName.trim()}
              onClick={() => setPage(2)}
            >
              Continue <ArrowRight size={15} />
            </button>
          </GlassCard>
        )}

        {/* PAGE 2: DEVICE REGISTRATION */}
        {page === 2 && (
          <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
              <Laptop size={22} color="#7B90C2" />
              <h2 style={{ margin: 0, fontSize: 20, fontWeight: 800 }}>Register this device</h2>
            </div>
            <p style={{ margin: 0, fontSize: 13, color: 'var(--td-text-muted)' }}>
              An Ed25519 cryptographic keypair is generated locally and never leaves this device.
            </p>
            <div>
              <label style={{ fontSize: 12, fontWeight: 600, color: 'var(--td-text-muted)', display: 'block', marginBottom: 6 }}>
                Device Name
              </label>
              <input
                className="td-input"
                value={deviceName}
                onChange={(e) => setDeviceName(e.target.value.slice(0, 48))}
              />
            </div>
            <button
              type="button"
              className="td-btn-primary"
              disabled={busyAuth || !deviceName.trim()}
              onClick={handleCreateFinish}
            >
              {busyAuth ? 'Creating account...' : 'Create & Register Device'}
            </button>
          </GlassCard>
        )}

        {/* PAGE 3: OPTIONAL PASSKEY SETUP */}
        {page === 3 && (
          <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 14, textAlign: 'center', alignItems: 'center' }}>
            <ShieldCheck size={36} color="#22C55E" />
            <h2 style={{ margin: 0, fontSize: 20, fontWeight: 800 }}>Add 1-Tap Passkey Restore?</h2>
            <p style={{ margin: 0, fontSize: 13, color: 'var(--td-text-muted)' }}>
              Optional: save a Passkey so you can restore your account anytime without typing a recovery key. You can also add this later in Settings.
            </p>
            <div style={{ display: 'flex', gap: 10, width: '100%' }}>
              <button
                type="button"
                className="td-btn-primary"
                style={{ flex: 1 }}
                onClick={() =>
                  registerPasskey().catch((err) => showToast((err as Error).message || 'Passkey unavailable'))
                }
              >
                <CheckCircle2 size={16} /> Add Passkey
              </button>
            </div>
          </GlassCard>
        )}

        {/* PAGE 4: RESTORE ACCOUNT */}
        {page === 4 && (
          <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
            <h2 style={{ margin: 0, fontSize: 20, fontWeight: 800 }}>Restore Existing Account</h2>
            <PillSegmentedControl
              options={['Approve Device', 'Recovery Key', 'Passkey']}
              selectedIndex={restoreTab}
              onSelect={(i) => {
                setRestoreTab(i);
                setErrorMsg(null);
                if (i === 0 && !deviceLinkInfo) {
                  startDeviceLink(deviceName).catch((e) => setErrorMsg((e as Error).message));
                }
              }}
            />

            {restoreTab === 0 && (
              <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 12, textAlign: 'center' }}>
                {deviceLinkError && (
                  <div style={{ fontSize: 12.5, color: 'var(--td-error)', fontWeight: 600 }}>
                    {deviceLinkError}
                  </div>
                )}
                {!deviceLinkInfo ? (
                  <button
                    type="button"
                    className="td-btn-primary"
                    onClick={() => {
                      setErrorMsg(null);
                      startDeviceLink(deviceName).catch((e) => setErrorMsg((e as Error).message));
                    }}
                  >
                    {deviceLinkError ? 'Generate New Code & QR' : 'Generate Link Code & QR'}
                  </button>
                ) : (
                  <>
                    <QrCodeBox value={deviceLinkInfo.qrPayload} size={184} />
                    <div className="mono" style={{ fontSize: 26, fontWeight: 800, letterSpacing: '0.18em', color: 'var(--td-accent-soft)' }}>
                      {deviceLinkInfo.linkCode}
                    </div>
                    <p style={{ margin: 0, fontSize: 13, color: 'var(--td-text-muted)' }}>
                      On your signed-in Android phone, open <strong>Security → Approve Another Device</strong> and scan this QR or enter the 6-digit code.
                    </p>
                  </>
                )}
              </div>
            )}

            {restoreTab === 1 && (
              <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
                <input
                  className="td-input"
                  placeholder="Username (@handle), Invite Code, or User ID"
                  value={recHandle}
                  onChange={(e) => setRecHandle(e.target.value)}
                />
                <input
                  className="td-input mono"
                  placeholder="TD-REC-XXXX-XXXX-XXXX-... (or trustdrop://recover link)"
                  value={recKey}
                  onChange={(e) => handleRecKeyInput(e.target.value)}
                />
                <button
                  type="button"
                  className="td-btn-primary"
                  disabled={busyAuth || !recHandle.trim() || !recKey.trim()}
                  onClick={handleRecoverKey}
                >
                  {busyAuth ? 'Restoring...' : 'Restore Account'}
                </button>
              </div>
            )}

            {restoreTab === 2 && (
              <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
                <input
                  className="td-input"
                  placeholder="Optional @username (leave blank for discoverable passkey)"
                  value={passkeyHandle}
                  onChange={(e) => setPasskeyHandle(e.target.value)}
                />
                <button
                  type="button"
                  className="td-btn-primary"
                  disabled={busyAuth}
                  onClick={handlePasskeySignIn}
                >
                  {busyAuth ? 'Verifying...' : 'Sign In with Passkey'}
                </button>
              </div>
            )}
          </GlassCard>
        )}
        <div style={{ textAlign: 'center', marginTop: 18, fontSize: 12, color: 'rgba(255,255,255,0.55)' }}>
          <a
            href="/privacy.html"
            target="_blank"
            rel="noopener noreferrer"
            style={{ color: 'rgba(255,255,255,0.72)', textDecoration: 'underline' }}
          >
            Privacy Policy
          </a>
        </div>
      </div>
    </div>
  );
};
