import React, { useState } from 'react';
import {
  Copy,
  Edit3,
  KeyRound,
  LogOut,
  RefreshCw,
  Server,
  Shield,
  Trash2,
  UserCheck,
  X,
} from 'lucide-react';
import { useTrustDrop } from '../state/TrustDropContext';
import {
  AvatarCircle,
  GlassCard,
  PillSegmentedControl,
  StatusBadge,
  ToggleSwitch,
} from '../components/CommonUi';
import { QrCodeBox } from '../components/QrComponents';
import { ThemeMode, TransferPermission } from '../types/trustdrop';

export const ProfileSettingsScreen: React.FC = () => {
  const {
    auth,
    userProfile,
    settings,
    wsConnected,
    fcmActiveOnServer,
    recoveryStatus,
    updateSettings,
    setServerUrls,
    updateProfile,
    checkUsername,
    suggestUsername,
    rotateInviteCode,
    rotateRecoveryKey,
    linkGoogleAccount,
    registerPasskey,
    approveDeviceLink,
    refreshAll,
    signOut,
    requestDataDeletion,
    finalizeAccountDeletionSignOut,
    showToast,
  } = useTrustDrop();

  const [showEditProfile, setShowEditProfile] = useState(false);
  const [editDisplay, setEditDisplay] = useState(userProfile.displayName);
  const [editUser, setEditUser] = useState(userProfile.username);
  const [showRecoveryModal, setShowRecoveryModal] = useState(false);
  const [showApproveModal, setShowApproveModal] = useState(false);
  const [approveCode, setApproveCode] = useState('');
  const [showServerModal, setShowServerModal] = useState(false);
  const [primaryUrl, setPrimaryUrl] = useState(auth?.serverUrl || '');
  const [backupUrl, setBackupUrl] = useState(auth?.backupServerUrl || '');
  const [showTerms, setShowTerms] = useState(false);
  const [showPrivacy, setShowPrivacy] = useState(false);
  const [showDeleteModal, setShowDeleteModal] = useState(false);

  // Deletion form
  const [delScope, setDelScope] = useState<'HISTORY_ONLY' | 'FULL_ACCOUNT'>('HISTORY_ONLY');
  const [delReason, setDelReason] = useState('No longer using TrustDrop');
  const [delFeedback, setDelFeedback] = useState('');
  const [delConfirmUser, setDelConfirmUser] = useState('');
  const [delResult, setDelResult] = useState<Awaited<ReturnType<typeof requestDataDeletion>> | null>(null);

  const themeOptions: ThemeMode[] = ['SYSTEM', 'DARK', 'LIGHT'];
  const policyOptions: TransferPermission[] = ['ASK_EVERY_TIME', 'ALWAYS_ACCEPT'];

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
      <div>
        <h1 style={{ margin: 0, fontSize: 24, fontWeight: 800 }}>Profile & Settings</h1>
        <div style={{ fontSize: 13, color: 'var(--td-text-muted)' }}>
          Identity, security, Bitcord Liquid Glass appearance, transfers & privacy
        </div>
      </div>

      {/* Profile Header Card */}
      <GlassCard style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 14, flexWrap: 'wrap' }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 14 }}>
          <AvatarCircle label={userProfile.displayName} size={56} online={wsConnected} />
          <div>
            <div style={{ fontWeight: 800, fontSize: 18 }}>{userProfile.displayName}</div>
            <div className="mono" style={{ fontSize: 13, color: 'var(--td-accent-soft)', fontWeight: 600 }}>
              {userProfile.username}
            </div>
            <div style={{ fontSize: 11, color: 'var(--td-text-muted)', marginTop: 2 }}>
              ID: <span className="mono">{userProfile.userId}</span> · Invite: <span className="mono">{userProfile.inviteCode}</span>
            </div>
          </div>
        </div>
        <div style={{ display: 'flex', gap: 8 }}>
          <button
            type="button"
            className="td-btn-secondary"
            onClick={() => {
              navigator.clipboard.writeText(userProfile.inviteCode);
              showToast('Invite code copied');
            }}
          >
            <Copy size={14} /> Copy Invite
          </button>
          <button
            type="button"
            className="td-btn-primary"
            onClick={() => {
              setEditDisplay(userProfile.displayName);
              setEditUser(userProfile.username);
              setShowEditProfile(true);
            }}
          >
            <Edit3 size={14} /> Edit Profile
          </button>
        </div>
      </GlassCard>

      {/* Appearance */}
      <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
        <div style={{ fontWeight: 700, fontSize: 14, color: 'var(--td-accent-soft)' }}>Appearance</div>
        <PillSegmentedControl
          options={['System', 'Dark', 'Light']}
          selectedIndex={themeOptions.indexOf(settings.themeMode)}
          onSelect={(i) => updateSettings({ themeMode: themeOptions[i] })}
        />
        <SettingToggle
          title="Liquid Glass Navigation"
          subtitle="Frosted refractive floating pill bar & top controls"
          checked={settings.liquidGlassEnabled}
          onChange={(v) => updateSettings({ liquidGlassEnabled: v })}
        />
        <SettingToggle
          title="Reduce Dynamic Blur"
          subtitle="Use crisp solid surfaces instead of live backdrop blur"
          checked={settings.reduceBlur}
          onChange={(v) => updateSettings({ reduceBlur: v })}
        />
      </GlassCard>

      {/* Security & Trust */}
      <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
        <div style={{ fontWeight: 700, fontSize: 14, color: 'var(--td-accent-soft)' }}>Security & Trust</div>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
          <div>
            <div style={{ fontWeight: 600, fontSize: 14 }}>Cryptographic Identity</div>
            <div style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>Non-extractable Ed25519 keypair + TLS 1.3</div>
          </div>
          <StatusBadge label="Active" tone="online" />
        </div>
        <SettingToggle
          title="Verify SHA-256 Integrity"
          subtitle="Verify file hash before marking transfer complete"
          checked={settings.autoVerifySha256}
          onChange={(v) => updateSettings({ autoVerifySha256: v })}
        />
        <SettingToggle
          title="Auto-Accept From My Devices"
          subtitle="Skip prompt for your own verified devices"
          checked={settings.autoAcceptOwnDevices}
          onChange={(v) => updateSettings({ autoAcceptOwnDevices: v })}
        />
        <div>
          <div style={{ fontSize: 12, color: 'var(--td-text-muted)', marginBottom: 6 }}>Default New-Contact Policy</div>
          <PillSegmentedControl
            options={['Ask every time', 'Always accept']}
            selectedIndex={Math.max(0, policyOptions.indexOf(settings.defaultPermission))}
            onSelect={(i) => updateSettings({ defaultPermission: policyOptions[i] })}
          />
        </div>
      </GlassCard>

      {/* Transfer & Network */}
      <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
        <div style={{ fontWeight: 700, fontSize: 14, color: 'var(--td-accent-soft)' }}>Transfer & Network</div>
        <SettingToggle
          title="Prefer Local LAN Direct"
          subtitle="Direct local WebRTC host candidates on same Wi-Fi"
          checked={settings.preferLanDirect}
          onChange={(v) => updateSettings({ preferLanDirect: v })}
        />
        <SettingToggle
          title="TURN Relay Fallback"
          subtitle="Route encrypted chunks via TURN/WS when direct NAT traversal fails"
          checked={settings.allowTurnFallback}
          onChange={(v) => updateSettings({ allowTurnFallback: v })}
        />
        <SettingToggle
          title="Transfer Notifications"
          subtitle="Notify on incoming requests and completed drops"
          checked={settings.notificationsEnabled}
          onChange={(v) => updateSettings({ notificationsEnabled: v })}
        />
        <SettingToggle
          title="FCM High-Priority Push"
          subtitle={fcmActiveOnServer ? 'Server FCM v1 active for mobile wake' : 'FCM enabled (links with Firebase project)'}
          checked={settings.fcmPushEnabled}
          onChange={(v) => updateSettings({ fcmPushEnabled: v })}
        />
        <SettingToggle
          title="Always Ready in Background"
          subtitle="Keep live WebSocket active while tab is open"
          checked={settings.alwaysReadyEnabled}
          onChange={(v) => updateSettings({ alwaysReadyEnabled: v })}
        />
      </GlassCard>

      {/* Storage & About */}
      <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
        <div style={{ fontWeight: 700, fontSize: 14, color: 'var(--td-accent-soft)' }}>Storage & About</div>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10 }}>
          <div>
            <div style={{ fontWeight: 600, fontSize: 14 }}>Download Folder</div>
            <div className="mono" style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>
              {settings.saveDirectory}
            </div>
          </div>
          <StatusBadge label="Browser Downloads" tone="muted" />
        </div>
        <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
          <button
            type="button"
            className="td-btn-secondary"
            onClick={() => {
              setPrimaryUrl(auth?.serverUrl || '');
              setBackupUrl(auth?.backupServerUrl || '');
              setShowServerModal(true);
            }}
          >
            <Server size={14} /> Server URLs
          </button>
          <button type="button" className="td-btn-secondary" onClick={() => showToast('Temporary cache cleared')}>
            Clear Transfer Cache
          </button>
        </div>
      </GlassCard>

      {/* Account, Recovery & Sync */}
      <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
        <div style={{ fontWeight: 700, fontSize: 14, color: 'var(--td-accent-soft)' }}>Account & Recovery</div>
        <ActionRow
          icon={<RefreshCw size={16} />}
          title="Sync & Reconnect"
          subtitle={wsConnected ? 'Real-time signaling active' : 'Tap to restore live delivery channel'}
          badge={wsConnected ? 'Live' : 'Offline'}
          onClick={() => refreshAll(true)}
        />
        <ActionRow
          icon={<UserCheck size={16} />}
          title={auth?.linkedGoogleEmail || recoveryStatus.googleEmail ? 'Google Account Linked' : 'Link Google Account'}
          subtitle={
            auth?.linkedGoogleEmail || recoveryStatus.googleEmail
              ? `All devices on ${auth?.linkedGoogleEmail || recoveryStatus.googleEmail} share this account`
              : 'Sign in with Gmail to unify devices & recover after browser reset'
          }
          badge={auth?.linkedGoogleEmail || recoveryStatus.googleEmail || 'Link'}
          onClick={() => linkGoogleAccount(false)}
        />
        <ActionRow
          icon={<KeyRound size={16} />}
          title="Passkey (1-Tap Restore)"
          subtitle="Save a WebAuthn passkey for instant recovery"
          badge={recoveryStatus.passkeyCount > 0 ? `${recoveryStatus.passkeyCount} saved` : 'Add'}
          onClick={() => registerPasskey().catch((e) => showToast((e as Error).message))}
        />
        <ActionRow
          icon={<Shield size={16} />}
          title="Recovery Key & Backup QR"
          subtitle="View or rotate your TD-REC recovery key"
          badge={auth?.savedRecoveryKey ? 'Saved' : recoveryStatus.hasRecoveryKey ? 'Active' : 'Manage'}
          onClick={() => setShowRecoveryModal(true)}
        />
        <ActionRow
          icon={<UserCheck size={16} />}
          title="Approve Another Device"
          subtitle="Enter 6-digit code from another device"
          badge="Link"
          onClick={() => setShowApproveModal(true)}
        />
        <ActionRow
          icon={<RefreshCw size={16} />}
          title="Rotate Invite Code"
          subtitle="Generate new 60-bit code (invalidates old code)"
          badge={userProfile.inviteCode}
          onClick={rotateInviteCode}
        />
        <ActionRow
          icon={<LogOut size={16} color="#EF4444" />}
          title="Sign Out Device Session"
          subtitle="Return to onboarding or switch accounts"
          onClick={signOut}
        />
      </GlassCard>

      {/* Legal, Privacy & Data */}
      <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
        <div style={{ fontWeight: 700, fontSize: 14, color: 'var(--td-accent-soft)' }}>Legal, Privacy & Data</div>
        <ActionRow
          title="Terms & Conditions"
          subtitle="Usage rules, file responsibility & service disclaimers"
          onClick={() => setShowTerms(true)}
        />
        <ActionRow
          title="Privacy Policy"
          subtitle="Zero file-byte storage, metadata & permissions explained"
          onClick={() => setShowPrivacy(true)}
        />
        <ActionRow
          icon={<Trash2 size={16} color="#EF4444" />}
          title="Request Data / Account Deletion"
          subtitle="Clear transfer history or schedule 30-day permanent account deletion"
          onClick={() => {
            setDelResult(null);
            setDelConfirmUser('');
            setShowDeleteModal(true);
          }}
        />
      </GlassCard>

      {/* Edit Profile Modal */}
      {showEditProfile && (
        <ModalShell title="Edit Profile" onClose={() => setShowEditProfile(false)}>
          <label style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>Display Name</label>
          <input className="td-input" value={editDisplay} onChange={(e) => setEditDisplay(e.target.value.slice(0, 32))} />
          <label style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>Username</label>
          <div style={{ display: 'flex', gap: 8 }}>
            <div style={{ position: 'relative', flex: 1 }}>
              <span style={{ position: 'absolute', left: 14, top: '50%', transform: 'translateY(-50%)', fontWeight: 700 }}>@</span>
              <input
                className="td-input"
                style={{ paddingLeft: 30 }}
                value={editUser.replace(/^@+/, '')}
                onChange={(e) => setEditUser(`@${e.target.value.replace(/@/g, '').trimStart().slice(0, 23)}`)}
              />
            </div>
            <button type="button" className="td-btn-secondary" onClick={() => suggestUsername().then(setEditUser).catch(() => {})}>
              <RefreshCw size={14} />
            </button>
          </div>
          <button
            type="button"
            className="td-btn-primary"
            onClick={async () => {
              try {
                const chk = await checkUsername(editUser);
                if (editUser.toLowerCase() !== userProfile.username.toLowerCase() && (!chk.valid || !chk.available)) {
                  showToast(chk.reason || 'Username unavailable');
                  return;
                }
                await updateProfile({ displayName: editDisplay.trim(), username: editUser });
                setShowEditProfile(false);
              } catch (e) {
                showToast((e as Error).message);
              }
            }}
          >
            Save Changes
          </button>
        </ModalShell>
      )}

      {/* Recovery Modal */}
      {showRecoveryModal && (
        <ModalShell title="Recovery Key & Backup QR" onClose={() => setShowRecoveryModal(false)}>
          {auth?.savedRecoveryKey ? (
            <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 12 }}>
              <QrCodeBox
                value={`trustdrop://recover?username=${encodeURIComponent(userProfile.username)}&key=${encodeURIComponent(auth.savedRecoveryKey)}`}
                size={180}
              />
              <div className="mono" style={{ fontSize: 12, wordBreak: 'break-all', textAlign: 'center' }}>
                {auth.savedRecoveryKey}
              </div>
              <button
                type="button"
                className="td-btn-secondary"
                onClick={() => {
                  navigator.clipboard.writeText(auth.savedRecoveryKey || '');
                  showToast('Recovery key copied');
                }}
              >
                <Copy size={14} /> Copy Key
              </button>
            </div>
          ) : (
            <div style={{ fontSize: 13, color: 'var(--td-text-muted)' }}>
              For security, recovery keys are only shown once when generated. Rotate below to create a fresh key.
            </div>
          )}
          <button type="button" className="td-btn-primary" onClick={() => rotateRecoveryKey().catch((e) => showToast((e as Error).message))}>
            Generate / Rotate Recovery Key
          </button>
        </ModalShell>
      )}

      {/* Approve Device Modal */}
      {showApproveModal && (
        <ModalShell title="Approve Another Device" onClose={() => setShowApproveModal(false)}>
          <div style={{ fontSize: 13, color: 'var(--td-text-muted)' }}>
            Enter the 6-digit link code shown on your new device.
          </div>
          <input className="td-input mono" placeholder="123456" value={approveCode} onChange={(e) => setApproveCode(e.target.value)} />
          <button
            type="button"
            className="td-btn-primary"
            disabled={!approveCode.trim()}
            onClick={async () => {
              try {
                await approveDeviceLink(approveCode.trim());
                setApproveCode('');
                setShowApproveModal(false);
              } catch (e) {
                showToast((e as Error).message);
              }
            }}
          >
            Approve Device
          </button>
        </ModalShell>
      )}

      {/* Server URLs Modal */}
      {showServerModal && (
        <ModalShell title="Backend Server URLs" onClose={() => setShowServerModal(false)}>
          <label style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>Primary Server (REST + WebSocket)</label>
          <input className="td-input mono" value={primaryUrl} onChange={(e) => setPrimaryUrl(e.target.value)} />
          <label style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>Backup Failover Server (24/7 REST)</label>
          <input className="td-input mono" value={backupUrl} onChange={(e) => setBackupUrl(e.target.value)} />
          <button
            type="button"
            className="td-btn-primary"
            onClick={() => {
              setServerUrls(primaryUrl, backupUrl);
              setShowServerModal(false);
            }}
          >
            Save URLs
          </button>
        </ModalShell>
      )}

      {/* Terms Modal */}
      {showTerms && (
        <ModalShell title="Terms & Conditions" onClose={() => setShowTerms(false)}>
          <div style={{ fontSize: 13, lineHeight: 1.55, color: 'var(--td-text-muted)', maxHeight: 360, overflowY: 'auto' }}>
            <p><strong>Effective Date:</strong> December 11, 2026</p>
            <p><strong>1. Acceptance:</strong> By creating or restoring a TrustDrop account, you agree to these Terms and our Privacy Policy.</p>
            <p><strong>2. Content Responsibility:</strong> You are solely responsible for files sent or received. Do not share malware or illegal content.</p>
            <p><strong>3. Cryptography & Backup:</strong> Authentication uses local Ed25519 keys. Link Google, a Passkey, or save a Recovery Key to restore after reinstall/browser reset.</p>
            <p><strong>4. Direct Transfers:</strong> Files flow over LAN HTTP, WebRTC DataChannels, or transient relay frames with SHA-256 verification.</p>
          </div>
        </ModalShell>
      )}

      {/* Privacy Modal */}
      {showPrivacy && (
        <ModalShell title="Privacy Policy" onClose={() => setShowPrivacy(false)}>
          <div style={{ fontSize: 13, lineHeight: 1.55, color: 'var(--td-text-muted)', maxHeight: 360, overflowY: 'auto' }}>
            <p><strong>Effective Date:</strong> December 11, 2026</p>
            <p><strong>1. Zero File Content Storage:</strong> TrustDrop never stores or scans transferred file bytes on backend servers.</p>
            <p><strong>2. Metadata Stored:</strong> @username, display name, invite code, device public keys, SHA-256 hash of recovery key, optional Google email/UID, and transfer history metadata.</p>
            <p><strong>3. Deletion Rights:</strong> Erase transfer history or schedule permanent account deletion (30-day grace period) anytime below.</p>
          </div>
        </ModalShell>
      )}

      {/* 30-Day Data / Account Deletion Modal */}
      {showDeleteModal && (
        <ModalShell
          title={delResult?.scheduledForPermanentDeletion ? 'Deletion Scheduled (30 Days)' : 'Request Data / Account Deletion'}
          onClose={() => {
            if (delResult?.scheduledForPermanentDeletion || delResult?.accountDeleted) {
              finalizeAccountDeletionSignOut();
            }
            setShowDeleteModal(false);
          }}
        >
          {delResult ? (
            <div style={{ fontSize: 13, lineHeight: 1.55 }}>
              {delResult.scheduledForPermanentDeletion || delResult.accountDeleted ? (
                <>
                  <p>
                    Your account is scheduled for permanent deletion on{' '}
                    <strong>{delResult.deletionScheduledFor?.slice(0, 10) || '30 days from today'}</strong> ({delResult.gracePeriodDays}-day grace period).
                  </p>
                  <p style={{ color: 'var(--td-text-muted)' }}>
                    If you log back in within 30 days using Google, Passkey, Recovery Key, or another signed-in device, your deletion request will be cancelled automatically and all data will remain intact.
                  </p>
                  <p className="mono" style={{ fontSize: 11 }}>Ref: {delResult.requestId}</p>
                </>
              ) : (
                <p style={{ color: 'var(--td-online)' }}>
                  Cleared {delResult.deletedHistoryCount} history item(s) and {delResult.deletedNotificationCount} alert(s). Ref: {delResult.requestId}
                </p>
              )}
            </div>
          ) : (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
              <PillSegmentedControl
                options={['History Only', 'Delete Full Account']}
                selectedIndex={delScope === 'HISTORY_ONLY' ? 0 : 1}
                onSelect={(i) => setDelScope(i === 0 ? 'HISTORY_ONLY' : 'FULL_ACCOUNT')}
              />
              <div style={{ fontSize: 12, color: delScope === 'FULL_ACCOUNT' ? 'var(--td-error)' : 'var(--td-text-muted)' }}>
                {delScope === 'FULL_ACCOUNT'
                  ? 'Schedules permanent deletion after 30 days (including Postgres & Firebase Auth cleanup). Logging back in within 30 days cancels deletion.'
                  : 'Clears transfer logs & notifications immediately while keeping your account.'}
              </div>
              <select className="td-input" value={delReason} onChange={(e) => setDelReason(e.target.value)}>
                <option>No longer using TrustDrop</option>
                <option>Privacy / clear history</option>
                <option>Switching to new device</option>
                <option>Other</option>
              </select>
              <input
                className="td-input"
                placeholder="Optional notes"
                value={delFeedback}
                onChange={(e) => setDelFeedback(e.target.value)}
              />
              {delScope === 'FULL_ACCOUNT' && (
                <input
                  className="td-input"
                  placeholder={`Type ${userProfile.username} to confirm`}
                  value={delConfirmUser}
                  onChange={(e) => setDelConfirmUser(e.target.value)}
                />
              )}
              <button
                type="button"
                className="td-btn-danger"
                disabled={delScope === 'FULL_ACCOUNT' && delConfirmUser.trim().toLowerCase() !== userProfile.username.toLowerCase()}
                onClick={async () => {
                  try {
                    const res = await requestDataDeletion({
                      scope: delScope,
                      confirmUsername: delConfirmUser.trim() || undefined,
                      reason: delReason,
                      feedback: delFeedback.trim() || undefined,
                    });
                    setDelResult(res);
                  } catch (e) {
                    showToast((e as Error).message);
                  }
                }}
              >
                Submit Deletion Request
              </button>
            </div>
          )}
        </ModalShell>
      )}
    </div>
  );
};

const SettingToggle: React.FC<{
  title: string;
  subtitle: string;
  checked: boolean;
  onChange: (v: boolean) => void;
}> = ({ title, subtitle, checked, onChange }) => (
  <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 14 }}>
    <div>
      <div style={{ fontWeight: 600, fontSize: 14 }}>{title}</div>
      <div style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>{subtitle}</div>
    </div>
    <ToggleSwitch checked={checked} onChange={onChange} />
  </div>
);

const ActionRow: React.FC<{
  icon?: React.ReactNode;
  title: string;
  subtitle: string;
  badge?: string;
  onClick: () => void;
}> = ({ icon, title, subtitle, badge, onClick }) => (
  <div
    className="td-row-hover"
    onClick={onClick}
    style={{
      display: 'flex',
      alignItems: 'center',
      justifyContent: 'space-between',
      gap: 12,
      padding: '10px 12px',
      borderRadius: 14,
      background: 'var(--td-pill-bg)',
    }}
  >
    <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
      {icon}
      <div>
        <div style={{ fontWeight: 600, fontSize: 14 }}>{title}</div>
        <div style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>{subtitle}</div>
      </div>
    </div>
    {badge && <StatusBadge label={badge} tone="accent" />}
  </div>
);

const ModalShell: React.FC<{ title: string; onClose: () => void; children: React.ReactNode }> = ({
  title,
  onClose,
  children,
}) => (
  <div
    style={{
      position: 'fixed',
      inset: 0,
      zIndex: 94,
      background: 'rgba(0,0,0,0.72)',
      backdropFilter: 'blur(12px)',
      display: 'grid',
      placeItems: 'center',
      padding: 18,
    }}
  >
    <div className="td-glass-card" style={{ width: '100%', maxWidth: 440, padding: 22, display: 'flex', flexDirection: 'column', gap: 12 }}>
      <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
        <div style={{ fontWeight: 800, fontSize: 17 }}>{title}</div>
        <button type="button" className="td-btn-secondary" style={{ padding: 7 }} onClick={onClose}>
          <X size={16} />
        </button>
      </div>
      {children}
    </div>
  </div>
);
