import React from 'react';
import { Bolt, RefreshCw, Send, Users } from 'lucide-react';
import { useTrustDrop } from '../state/TrustDropContext';
import {
  AvatarCircle,
  DeviceTypeIcon,
  GlassCard,
  SkeletonCard,
  StatusBadge,
} from '../components/CommonUi';
import { SendTarget } from '../components/TransferModals';

interface HomeProps {
  onOpenQuickTransfer: (mode?: 'send' | 'receive' | null) => void;
  onSelectSendTarget: (target: SendTarget) => void;
  onNavigateTab: (tab: 'home' | 'devices' | 'groups' | 'transfers' | 'settings') => void;
}

export const HomeScreen: React.FC<HomeProps> = ({
  onOpenQuickTransfer,
  onSelectSendTarget,
  onNavigateTab,
}) => {
  const {
    userProfile,
    devices,
    contacts,
    groups,
    activeTransfers,
    wsConnected,
    isInitialLoading,
    isRefreshing,
    refreshAll,
  } = useTrustDrop();

  const acceptedContacts = contacts.filter((c) => c.status === 'ACCEPTED');
  const otherOwnDevices = devices.filter((d) => !d.isCurrentDevice && !d.isRevoked);

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 18 }}>
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 12 }}>
        <div>
          <h1 style={{ margin: 0, fontSize: 26, fontWeight: 800, letterSpacing: '-0.02em' }}>
            Hi, {userProfile.displayName}
          </h1>
          <div style={{ fontSize: 13, color: 'var(--td-text-muted)', display: 'flex', alignItems: 'center', gap: 8, marginTop: 4 }}>
            <span className="mono">{userProfile.username}</span>
            <StatusBadge label={wsConnected ? 'Live Synced' : 'Reconnecting'} tone={wsConnected ? 'online' : 'warn'} />
          </div>
        </div>
        <button
          type="button"
          className="td-btn-secondary"
          disabled={isRefreshing}
          onClick={() => refreshAll(true)}
          title="Refresh"
        >
          <RefreshCw size={15} className={isRefreshing ? 'spin' : ''} /> Refresh
        </button>
      </div>

      {/* Quick Transfer Card */}
      <GlassCard
        style={{
          background: 'linear-gradient(135deg, rgba(72,89,130,0.34), rgba(16,17,20,0.75))',
          border: '1px solid rgba(123,144,194,0.45)',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'space-between',
          gap: 14,
          flexWrap: 'wrap',
        }}
      >
        <div>
          <div style={{ display: 'flex', alignItems: 'center', gap: 7, fontWeight: 800, fontSize: 16 }}>
            <Bolt size={18} color="#7B90C2" /> Quick Transfer
          </div>
          <div style={{ fontSize: 13, color: 'var(--td-text-muted)', marginTop: 4 }}>
            Share via one-time QR or link without adding contacts
          </div>
        </div>
        <div style={{ display: 'flex', gap: 8 }}>
          <button type="button" className="td-btn-primary" onClick={() => onOpenQuickTransfer('send')}>
            Send
          </button>
          <button type="button" className="td-btn-secondary" onClick={() => onOpenQuickTransfer('receive')}>
            Receive
          </button>
        </div>
      </GlassCard>

      {/* Active Transfers */}
      {activeTransfers.length > 0 && (
        <div>
          <div style={{ display: 'flex', justifyContent: 'space-between', marginBottom: 8 }}>
            <span style={{ fontWeight: 700, fontSize: 14 }}>Active Transfers</span>
            <button
              type="button"
              onClick={() => onNavigateTab('transfers')}
              style={{ background: 'none', border: 'none', color: 'var(--td-accent-soft)', fontWeight: 600, cursor: 'pointer' }}
            >
              View All
            </button>
          </div>
          <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
            {activeTransfers.slice(0, 3).map((t) => (
              <div key={t.transferId}>
                <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: 13, fontWeight: 600 }}>
                  <span>{t.fileName}</span>
                  <span>{Math.round(t.progress * 100)}% · {t.speedLabel}</span>
                </div>
                <div style={{ height: 6, borderRadius: 999, background: 'var(--td-surface-high)', marginTop: 6, overflow: 'hidden' }}>
                  <div style={{ width: `${Math.round(t.progress * 100)}%`, height: '100%', background: 'var(--td-accent-soft)' }} />
                </div>
              </div>
            ))}
          </GlassCard>
        </div>
      )}

      {/* My Own Trusted Devices */}
      <div>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8 }}>
          <span style={{ fontWeight: 700, fontSize: 14 }}>My Trusted Devices ({otherOwnDevices.length})</span>
          <button
            type="button"
            onClick={() => onNavigateTab('devices')}
            style={{ background: 'none', border: 'none', color: 'var(--td-accent-soft)', fontWeight: 600, cursor: 'pointer' }}
          >
            Manage
          </button>
        </div>
        {isInitialLoading && devices.length === 0 ? (
          <SkeletonCard rows={2} />
        ) : otherOwnDevices.length === 0 ? (
          <GlassCard style={{ fontSize: 13, color: 'var(--td-text-muted)' }}>
            Sign in with the same Google account on your Android phone or TV and they will appear here automatically as trusted own devices.
          </GlassCard>
        ) : (
          <GlassCard style={{ padding: 6, display: 'flex', flexDirection: 'column' }}>
            {otherOwnDevices.map((d, idx) => (
              <div
                key={d.deviceId}
                className="td-row-hover"
                onClick={() =>
                  onSelectSendTarget({
                    deviceId: d.deviceId,
                    deviceName: d.name,
                    peerName: 'My Device',
                    peerUsername: userProfile.username,
                  })
                }
                style={{
                  display: 'flex',
                  alignItems: 'center',
                  justifyContent: 'space-between',
                  padding: '12px 14px',
                  borderTop: idx > 0 ? '1px solid var(--td-border)' : 'none',
                  borderRadius: 14,
                }}
              >
                <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
                  <div style={{ width: 38, height: 38, borderRadius: 12, background: 'var(--td-pill-bg)', display: 'grid', placeItems: 'center' }}>
                    <DeviceTypeIcon type={d.type} size={18} />
                  </div>
                  <div>
                    <div style={{ fontWeight: 700, fontSize: 14 }}>{d.name}</div>
                    <div style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>{d.lastSeen}</div>
                  </div>
                </div>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                  <StatusBadge label={d.isOnline ? 'Online' : 'Offline'} tone={d.isOnline ? 'online' : 'muted'} />
                  <Send size={15} color="#7B90C2" />
                </div>
              </div>
            ))}
          </GlassCard>
        )}
      </div>

      {/* Trusted Contacts */}
      <div>
        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8 }}>
          <span style={{ fontWeight: 700, fontSize: 14 }}>Trusted Contacts ({acceptedContacts.length})</span>
          <button
            type="button"
            onClick={() => onNavigateTab('devices')}
            style={{ background: 'none', border: 'none', color: 'var(--td-accent-soft)', fontWeight: 600, cursor: 'pointer' }}
          >
            See All
          </button>
        </div>
        {acceptedContacts.length === 0 ? (
          <GlassCard style={{ fontSize: 13, color: 'var(--td-text-muted)' }}>
            No trusted contacts yet. Open Devices to add someone by @username, invite code, or QR.
          </GlassCard>
        ) : (
          <GlassCard style={{ padding: 6 }}>
            {acceptedContacts.slice(0, 5).map((c, idx) => {
              const online = c.devices.some((d) => d.isOnline && !d.isRevoked);
              const targetDev = c.devices.find((d) => d.isOnline && !d.isRevoked) || c.devices.find((d) => !d.isRevoked);
              return (
                <div
                  key={c.contactId}
                  className="td-row-hover"
                  onClick={() => {
                    if (targetDev) {
                      onSelectSendTarget({
                        deviceId: targetDev.deviceId,
                        deviceName: targetDev.name,
                        peerName: c.nickname || c.displayName,
                        peerUsername: c.username,
                      });
                    }
                  }}
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'space-between',
                    padding: '12px 14px',
                    borderTop: idx > 0 ? '1px solid var(--td-border)' : 'none',
                    borderRadius: 14,
                  }}
                >
                  <div style={{ display: 'flex', alignItems: 'center', gap: 12 }}>
                    <AvatarCircle label={c.nickname || c.displayName} online={online} />
                    <div>
                      <div style={{ fontWeight: 700, fontSize: 14 }}>{c.nickname || c.displayName}</div>
                      <div style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>
                        {c.username} · {c.devices.length} device(s)
                      </div>
                    </div>
                  </div>
                  <StatusBadge label={online ? 'Online' : 'Offline'} tone={online ? 'online' : 'muted'} />
                </div>
              );
            })}
          </GlassCard>
        )}
      </div>

      {/* Groups Summary */}
      {groups.length > 0 && (
        <div>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8 }}>
            <span style={{ fontWeight: 700, fontSize: 14 }}>Groups ({groups.length})</span>
            <button
              type="button"
              onClick={() => onNavigateTab('groups')}
              style={{ background: 'none', border: 'none', color: 'var(--td-accent-soft)', fontWeight: 600, cursor: 'pointer' }}
            >
              Open Groups
            </button>
          </div>
          <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(200px, 1fr))', gap: 10 }}>
            {groups.slice(0, 4).map((g) => (
              <GlassCard key={g.groupId} style={{ padding: 14 }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontWeight: 700, fontSize: 14 }}>
                  <Users size={16} color="#7B90C2" /> {g.name}
                </div>
                <div style={{ fontSize: 12, color: 'var(--td-text-muted)', marginTop: 4 }}>
                  {g.members.length} members · {g.members.filter((m) => m.isOnline).length} online
                </div>
              </GlassCard>
            ))}
          </div>
        </div>
      )}
    </div>
  );
};
