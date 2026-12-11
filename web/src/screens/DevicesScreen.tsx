import React, { useState } from 'react';
import {
  Check,
  Edit3,
  QrCode,
  ScanLine,
  Search,
  Send,
  ShieldOff,
  Star,
  Trash2,
  Tv,
  UserPlus,
  X,
} from 'lucide-react';
import { useTrustDrop } from '../state/TrustDropContext';
import {
  AvatarCircle,
  DeviceTypeIcon,
  GlassCard,
  PillSegmentedControl,
  StatusBadge,
} from '../components/CommonUi';
import { QrCodeBox, QrScannerModal } from '../components/QrComponents';
import { SendTarget } from '../components/TransferModals';
import { TransferPermission, TrustedContact, UserDevice } from '../types/trustdrop';

export const DevicesScreen: React.FC<{
  onSelectSendTarget: (target: SendTarget) => void;
}> = ({ onSelectSendTarget }) => {
  const {
    userProfile,
    devices,
    contacts,
    sendContactRequest,
    acceptContact,
    rejectContact,
    patchContact,
    deleteContact,
    renameDevice,
    revokeDevice,
    deleteDevice,
    claimTvPair,
    approveDeviceLink,
    showToast,
  } = useTrustDrop();

  const [tab, setTab] = useState(0); // 0 = Contacts/Devices, 1 = My Own Devices
  const [search, setSearch] = useState('');
  const [addQuery, setAddQuery] = useState('');
  const [showAddBox, setShowAddBox] = useState(false);
  const [showMyQr, setShowMyQr] = useState(false);
  const [showScanner, setShowScanner] = useState(false);
  const [selectedContact, setSelectedContact] = useState<TrustedContact | null>(null);
  const [nickInput, setNickInput] = useState('');
  const [renamingDev, setRenamingDev] = useState<UserDevice | null>(null);
  const [devNameInput, setDevNameInput] = useState('');
  const [approveInput, setApproveInput] = useState('');
  const [showApproveModal, setShowApproveModal] = useState(false);

  const incoming = contacts.filter((c) => c.status === 'PENDING_INCOMING');
  const outgoing = contacts.filter((c) => c.status === 'PENDING_OUTGOING');
  const accepted = contacts.filter(
    (c) =>
      c.status === 'ACCEPTED' &&
      (!search.trim() ||
        c.displayName.toLowerCase().includes(search.toLowerCase()) ||
        (c.nickname || '').toLowerCase().includes(search.toLowerCase()) ||
        c.username.toLowerCase().includes(search.toLowerCase())),
  );

  const handleQrPayload = async (raw: string) => {
    try {
      if (raw.includes('tv-pair') || raw.startsWith('tvpair_')) {
        const token = raw.includes('token=')
          ? new URL(raw).searchParams.get('token') || raw
          : raw.split('/').pop()?.split('?')[0] || raw;
        await claimTvPair(token);
      } else if (raw.includes('device-link') || /^\d{6}$/.test(raw.trim())) {
        await approveDeviceLink(raw.trim());
      } else {
        let q = raw.trim();
        if (q.includes('code=')) q = new URL(q).searchParams.get('code') || q;
        else if (q.includes('user=')) q = new URL(q).searchParams.get('user') || q;
        await sendContactRequest(q);
      }
    } catch (e) {
      showToast((e as Error).message || 'Could not process QR code');
    }
  };

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', flexWrap: 'wrap', gap: 10 }}>
        <div>
          <h1 style={{ margin: 0, fontSize: 24, fontWeight: 800 }}>Devices & Contacts</h1>
          <div style={{ fontSize: 13, color: 'var(--td-text-muted)' }}>
            Trusted people, own devices & per-contact permissions
          </div>
        </div>
        <div style={{ display: 'flex', gap: 8 }}>
          <button type="button" className="td-btn-secondary" onClick={() => setShowMyQr(true)}>
            <QrCode size={15} /> My QR
          </button>
          <button type="button" className="td-btn-secondary" onClick={() => setShowScanner(true)}>
            <ScanLine size={15} /> Scan QR
          </button>
          <button type="button" className="td-btn-primary" onClick={() => setShowAddBox((v) => !v)}>
            <UserPlus size={15} /> Add
          </button>
        </div>
      </div>

      <PillSegmentedControl
        options={[`Trusted People (${accepted.length})`, `My Devices (${devices.length})`]}
        selectedIndex={tab}
        onSelect={setTab}
      />

      {showAddBox && (
        <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
          <div style={{ fontWeight: 700, fontSize: 14 }}>Add Trusted Contact</div>
          <div style={{ display: 'flex', gap: 8 }}>
            <input
              className="td-input"
              placeholder="Enter @username or TD-XXXX-XXXX-XXXX invite code"
              value={addQuery}
              onChange={(e) => setAddQuery(e.target.value)}
            />
            <button
              type="button"
              className="td-btn-primary"
              disabled={!addQuery.trim()}
              onClick={async () => {
                try {
                  await sendContactRequest(addQuery.trim());
                  setAddQuery('');
                  setShowAddBox(false);
                } catch (e) {
                  showToast((e as Error).message);
                }
              }}
            >
              Send Request
            </button>
          </div>
        </GlassCard>
      )}

      {tab === 0 && (
        <>
          <div style={{ position: 'relative' }}>
            <Search size={16} style={{ position: 'absolute', left: 14, top: '50%', transform: 'translateY(-50%)', color: 'var(--td-text-muted)' }} />
            <input
              className="td-input"
              style={{ paddingLeft: 38 }}
              placeholder="Search contacts or @username..."
              value={search}
              onChange={(e) => setSearch(e.target.value)}
            />
          </div>

          {incoming.length > 0 && (
            <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
              <div style={{ fontWeight: 700, fontSize: 13, color: 'var(--td-accent-soft)' }}>
                Incoming Trust Requests ({incoming.length})
              </div>
              {incoming.map((c) => (
                <div key={c.contactId} style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
                  <div>
                    <div style={{ fontWeight: 700, fontSize: 14 }}>{c.displayName}</div>
                    <div style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>{c.username}</div>
                  </div>
                  <div style={{ display: 'flex', gap: 6 }}>
                    <button type="button" className="td-btn-primary" style={{ padding: '7px 14px' }} onClick={() => acceptContact(c.contactId)}>
                      <Check size={14} /> Accept
                    </button>
                    <button type="button" className="td-btn-secondary" style={{ padding: '7px 12px' }} onClick={() => rejectContact(c.contactId)}>
                      Decline
                    </button>
                  </div>
                </div>
              ))}
            </GlassCard>
          )}

          {outgoing.length > 0 && (
            <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
              <div style={{ fontWeight: 700, fontSize: 13, color: 'var(--td-text-muted)' }}>
                Pending Sent Requests ({outgoing.length})
              </div>
              {outgoing.map((c) => (
                <div key={c.contactId} style={{ display: 'flex', justifyContent: 'space-between', fontSize: 13 }}>
                  <span>{c.displayName} ({c.username})</span>
                  <StatusBadge label="Pending" tone="warn" />
                </div>
              ))}
            </GlassCard>
          )}

          {accepted.length === 0 ? (
            <GlassCard style={{ textAlign: 'center', color: 'var(--td-text-muted)', fontSize: 13 }}>
              No trusted contacts match your filter.
            </GlassCard>
          ) : (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
              {accepted.map((c) => {
                const online = c.devices.some((d) => d.isOnline && !d.isRevoked);
                return (
                  <GlassCard key={c.contactId} style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
                    <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
                      <div
                        style={{ display: 'flex', alignItems: 'center', gap: 12, cursor: 'pointer', flex: 1 }}
                        onClick={() => {
                          setSelectedContact(c);
                          setNickInput(c.nickname || '');
                        }}
                      >
                        <AvatarCircle label={c.nickname || c.displayName} online={online} />
                        <div>
                          <div style={{ fontWeight: 700, fontSize: 15, display: 'flex', alignItems: 'center', gap: 6 }}>
                            {c.nickname || c.displayName}
                            {c.isFavourite && <Star size={14} fill="#F59E0B" color="#F59E0B" />}
                          </div>
                          <div style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>
                            {c.username} · Policy: {c.permission.replace(/_/g, ' ')}
                          </div>
                        </div>
                      </div>
                      <button
                        type="button"
                        className="td-btn-secondary"
                        style={{ padding: '7px 12px', fontSize: 12 }}
                        onClick={() => {
                          setSelectedContact(c);
                          setNickInput(c.nickname || '');
                        }}
                      >
                        Manage
                      </button>
                    </div>

                    {c.devices.filter((d) => !d.isRevoked).length > 0 && (
                      <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8 }}>
                        {c.devices
                          .filter((d) => !d.isRevoked)
                          .map((d) => (
                            <button
                              key={d.deviceId}
                              type="button"
                              className="td-btn-secondary"
                              style={{ padding: '7px 12px', fontSize: 12 }}
                              onClick={() =>
                                onSelectSendTarget({
                                  deviceId: d.deviceId,
                                  deviceName: d.name,
                                  peerName: c.nickname || c.displayName,
                                  peerUsername: c.username,
                                })
                              }
                            >
                              <DeviceTypeIcon type={d.type} size={14} />
                              {d.name}
                              <span
                                style={{
                                  width: 7,
                                  height: 7,
                                  borderRadius: 999,
                                  background: d.isOnline ? '#22C55E' : '#8E8E93',
                                }}
                              />
                              <Send size={12} />
                            </button>
                          ))}
                      </div>
                    )}
                  </GlassCard>
                );
              })}
            </div>
          )}
        </>
      )}

      {tab === 1 && (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
          <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
            <button type="button" className="td-btn-primary" onClick={() => setShowApproveModal(true)}>
              Approve Another Device (6-Digit Code)
            </button>
            <button type="button" className="td-btn-secondary" onClick={() => setShowScanner(true)}>
              <Tv size={15} /> Pair Android TV QR
            </button>
          </div>
          {devices.map((d) => (
            <GlassCard key={d.deviceId} style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12, flexWrap: 'wrap' }}>
              <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
                <div style={{ width: 42, height: 42, borderRadius: 14, background: 'var(--td-pill-bg)', display: 'grid', placeItems: 'center' }}>
                  <DeviceTypeIcon type={d.type} size={20} />
                </div>
                <div>
                  <div style={{ fontWeight: 700, fontSize: 15, display: 'flex', alignItems: 'center', gap: 8 }}>
                    {d.name}
                    {d.isCurrentDevice && <StatusBadge label="This Device" tone="accent" />}
                    {d.isRevoked && <StatusBadge label="Revoked" tone="error" />}
                  </div>
                  <div className="mono" style={{ fontSize: 11, color: 'var(--td-text-muted)' }}>
                    {d.publicKeyFingerprint} · {d.lastSeen}
                  </div>
                </div>
              </div>
              <div style={{ display: 'flex', gap: 6 }}>
                {!d.isCurrentDevice && !d.isRevoked && (
                  <button
                    type="button"
                    className="td-btn-primary"
                    style={{ padding: '7px 12px', fontSize: 12 }}
                    onClick={() =>
                      onSelectSendTarget({
                        deviceId: d.deviceId,
                        deviceName: d.name,
                        peerName: 'My Device',
                        peerUsername: userProfile.username,
                      })
                    }
                  >
                    <Send size={13} /> Send
                  </button>
                )}
                <button
                  type="button"
                  className="td-btn-secondary"
                  style={{ padding: 7 }}
                  onClick={() => {
                    setRenamingDev(d);
                    setDevNameInput(d.name);
                  }}
                >
                  <Edit3 size={14} />
                </button>
                {!d.isCurrentDevice && !d.isRevoked && (
                  <button type="button" className="td-btn-secondary" style={{ padding: 7 }} onClick={() => revokeDevice(d.deviceId)}>
                    <ShieldOff size={14} />
                  </button>
                )}
                {!d.isCurrentDevice && (
                  <button type="button" className="td-btn-danger" style={{ padding: 7 }} onClick={() => deleteDevice(d.deviceId)}>
                    <Trash2 size={14} />
                  </button>
                )}
              </div>
            </GlassCard>
          ))}
        </div>
      )}

      {/* Contact Details Modal */}
      {selectedContact && (
        <div style={{ position: 'fixed', inset: 0, zIndex: 92, background: 'rgba(0,0,0,0.72)', backdropFilter: 'blur(12px)', display: 'grid', placeItems: 'center', padding: 18 }}>
          <div className="td-glass-card" style={{ width: '100%', maxWidth: 420, padding: 22, display: 'flex', flexDirection: 'column', gap: 14 }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <div style={{ fontWeight: 800, fontSize: 17 }}>{selectedContact.displayName}</div>
              <button type="button" className="td-btn-secondary" style={{ padding: 7 }} onClick={() => setSelectedContact(null)}>
                <X size={16} />
              </button>
            </div>
            <div>
              <label style={{ fontSize: 12, color: 'var(--td-text-muted)', display: 'block', marginBottom: 6 }}>Private Nickname</label>
              <div style={{ display: 'flex', gap: 8 }}>
                <input className="td-input" value={nickInput} onChange={(e) => setNickInput(e.target.value)} placeholder="Optional nickname" />
                <button
                  type="button"
                  className="td-btn-primary"
                  onClick={async () => {
                    await patchContact(selectedContact.contactId, { nickname: nickInput });
                    setSelectedContact(null);
                  }}
                >
                  Save
                </button>
              </div>
            </div>
            <div>
              <label style={{ fontSize: 12, color: 'var(--td-text-muted)', display: 'block', marginBottom: 6 }}>Incoming Transfer Policy</label>
              <PillSegmentedControl
                options={['Always Accept', 'Ask Every Time', 'Block']}
                selectedIndex={(['ALWAYS_ACCEPT', 'ASK_EVERY_TIME', 'BLOCK'] as TransferPermission[]).indexOf(selectedContact.permission)}
                onSelect={async (i) => {
                  const perm = (['ALWAYS_ACCEPT', 'ASK_EVERY_TIME', 'BLOCK'] as TransferPermission[])[i];
                  await patchContact(selectedContact.contactId, { permission: perm });
                  setSelectedContact({ ...selectedContact, permission: perm });
                }}
              />
            </div>
            <div style={{ display: 'flex', gap: 8 }}>
              <button
                type="button"
                className="td-btn-secondary"
                style={{ flex: 1 }}
                onClick={async () => {
                  await patchContact(selectedContact.contactId, { isFavourite: !selectedContact.isFavourite });
                  setSelectedContact({ ...selectedContact, isFavourite: !selectedContact.isFavourite });
                }}
              >
                <Star size={14} /> {selectedContact.isFavourite ? 'Unfavourite' : 'Favourite'}
              </button>
              <button
                type="button"
                className="td-btn-danger"
                style={{ flex: 1 }}
                onClick={async () => {
                  await deleteContact(selectedContact.contactId);
                  setSelectedContact(null);
                }}
              >
                Remove Contact
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Rename Device Modal */}
      {renamingDev && (
        <div style={{ position: 'fixed', inset: 0, zIndex: 92, background: 'rgba(0,0,0,0.72)', backdropFilter: 'blur(12px)', display: 'grid', placeItems: 'center', padding: 18 }}>
          <div className="td-glass-card" style={{ width: '100%', maxWidth: 380, padding: 20, display: 'flex', flexDirection: 'column', gap: 12 }}>
            <div style={{ fontWeight: 700, fontSize: 16 }}>Rename Device</div>
            <input className="td-input" value={devNameInput} onChange={(e) => setDevNameInput(e.target.value)} />
            <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end' }}>
              <button type="button" className="td-btn-secondary" onClick={() => setRenamingDev(null)}>Cancel</button>
              <button
                type="button"
                className="td-btn-primary"
                onClick={async () => {
                  await renameDevice(renamingDev.deviceId, devNameInput.trim());
                  setRenamingDev(null);
                }}
              >
                Save
              </button>
            </div>
          </div>
        </div>
      )}

      {/* Approve Another Device Modal */}
      {showApproveModal && (
        <div style={{ position: 'fixed', inset: 0, zIndex: 92, background: 'rgba(0,0,0,0.72)', backdropFilter: 'blur(12px)', display: 'grid', placeItems: 'center', padding: 18 }}>
          <div className="td-glass-card" style={{ width: '100%', maxWidth: 400, padding: 20, display: 'flex', flexDirection: 'column', gap: 12 }}>
            <div style={{ fontWeight: 700, fontSize: 16 }}>Approve Another Device</div>
            <div style={{ fontSize: 13, color: 'var(--td-text-muted)' }}>
              Enter the 6-digit link code shown on your new device or scan its QR.
            </div>
            <input
              className="td-input mono"
              placeholder="123456"
              value={approveInput}
              onChange={(e) => setApproveInput(e.target.value)}
            />
            <div style={{ display: 'flex', gap: 8, justifyContent: 'flex-end' }}>
              <button type="button" className="td-btn-secondary" onClick={() => setShowApproveModal(false)}>Cancel</button>
              <button
                type="button"
                className="td-btn-primary"
                disabled={!approveInput.trim()}
                onClick={async () => {
                  try {
                    await approveDeviceLink(approveInput.trim());
                    setApproveInput('');
                    setShowApproveModal(false);
                  } catch (e) {
                    showToast((e as Error).message);
                  }
                }}
              >
                Approve
              </button>
            </div>
          </div>
        </div>
      )}

      {/* My QR Modal */}
      {showMyQr && (
        <div style={{ position: 'fixed', inset: 0, zIndex: 92, background: 'rgba(0,0,0,0.72)', backdropFilter: 'blur(12px)', display: 'grid', placeItems: 'center', padding: 18 }}>
          <div className="td-glass-card" style={{ width: '100%', maxWidth: 360, padding: 22, display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 12 }}>
            <div style={{ fontWeight: 800, fontSize: 17 }}>My TrustDrop QR</div>
            <QrCodeBox value={`trustdrop://add?code=${encodeURIComponent(userProfile.inviteCode)}&user=${encodeURIComponent(userProfile.username)}`} size={196} />
            <div className="mono" style={{ fontSize: 13, fontWeight: 700 }}>{userProfile.username}</div>
            <div className="mono" style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>{userProfile.inviteCode}</div>
            <button type="button" className="td-btn-secondary" style={{ width: '100%' }} onClick={() => setShowMyQr(false)}>
              Close
            </button>
          </div>
        </div>
      )}

      {showScanner && (
        <QrScannerModal
          onClose={() => setShowScanner(false)}
          onScan={(val) => {
            setShowScanner(false);
            handleQrPayload(val);
          }}
        />
      )}
    </div>
  );
};
