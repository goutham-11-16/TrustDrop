import React, { useEffect, useMemo, useState } from 'react';
import {
  ArrowLeftRight,
  Bell,
  Bolt,
  Home,
  Laptop,
  Settings,
  Users,
} from 'lucide-react';
import { TrustDropProvider, useTrustDrop } from './state/TrustDropContext';
import {
  AvatarCircle,
  MeshBackground,
  StatusBadge,
  TrustDropLogo,
  WebPlatformBadge,
} from './components/CommonUi';
import {
  DeletionCancelledModal,
  IncomingTransferModal,
  SendFilesModal,
  SendTarget,
} from './components/TransferModals';
import { OnboardingScreen } from './screens/OnboardingScreen';
import { QuickTransferScreen } from './screens/QuickTransferScreen';
import { HomeScreen } from './screens/HomeScreen';
import { DevicesScreen } from './screens/DevicesScreen';
import { GroupsScreen } from './screens/GroupsScreen';
import { TransfersScreen } from './screens/TransfersScreen';
import { NotificationsScreen } from './screens/NotificationsScreen';
import { ProfileSettingsScreen } from './screens/ProfileSettingsScreen';

type TabKey = 'home' | 'devices' | 'groups' | 'transfers' | 'notifications' | 'settings' | 'quick';

const MainShell: React.FC = () => {
  const {
    isSignedIn,
    userProfile,
    wsConnected,
    notifications,
    activeTransfers,
    transferViewTrigger,
    toast,
  } = useTrustDrop();

  const searchParams = useMemo(() => new URLSearchParams(window.location.search), []);
  const initialQuickReceive = searchParams.get('quick');
  const initialQuickSend = searchParams.get('quick-send');
  const initialQuickParam = initialQuickSend || initialQuickReceive;
  const initialQuickMode: 'send' | 'receive' | null = initialQuickSend
    ? 'receive'
    : initialQuickReceive
      ? 'send'
      : null;

  const [tab, setTab] = useState<TabKey>(initialQuickParam ? 'quick' : 'home');
  const [guestQuickMode, setGuestQuickMode] = useState<'send' | 'receive' | null>(initialQuickMode);
  const [sendTarget, setSendTarget] = useState<SendTarget | null>(null);

  useEffect(() => {
    if (isSignedIn && transferViewTrigger > 0) {
      setTab('transfers');
    }
  }, [isSignedIn, transferViewTrigger]);

  const unreadNotifs = notifications.filter((n) => n.unread).length;

  // Logged-out experience
  if (!isSignedIn) {
    return (
      <>
        {guestQuickMode !== null ? (
          <div style={{ minHeight: '100vh', position: 'relative', padding: '24px 18px 48px', display: 'flex', justifyContent: 'center' }}>
            <MeshBackground />
            <div style={{ width: '100%', maxWidth: 680, position: 'relative', zIndex: 2 }}>
              <QuickTransferScreen
                initialMode={guestQuickMode}
                initialQuickToken={initialQuickParam}
                onBack={() => setGuestQuickMode(null)}
              />
            </div>
          </div>
        ) : (
          <OnboardingScreen onOpenGuestQuickTransfer={(mode) => setGuestQuickMode(mode)} />
        )}
        <IncomingTransferModal />
        {toast && <ToastPill message={toast} />}
      </>
    );
  }

  const navItems: Array<{ key: TabKey; label: string; icon: React.ReactNode; badge?: number }> = [
    { key: 'home', label: 'Home', icon: <Home size={18} /> },
    { key: 'devices', label: 'Devices', icon: <Laptop size={18} /> },
    { key: 'groups', label: 'Groups', icon: <Users size={18} /> },
    { key: 'transfers', label: 'Transfers', icon: <ArrowLeftRight size={18} />, badge: activeTransfers.length },
    { key: 'notifications', label: 'Alerts', icon: <Bell size={18} />, badge: unreadNotifs },
    { key: 'settings', label: 'Settings', icon: <Settings size={18} /> },
  ];

  return (
    <div style={{ minHeight: '100vh', position: 'relative', display: 'flex' }}>
      <MeshBackground subtle />

      {/* Desktop Left Glass Sidebar */}
      <aside
        className="td-glass-nav td-desktop-sidebar"
        style={{
          width: 248,
          margin: 14,
          borderRadius: 24,
          padding: 16,
          display: 'flex',
          flexDirection: 'column',
          justifyContent: 'space-between',
          position: 'sticky',
          top: 14,
          height: 'calc(100vh - 28px)',
          zIndex: 10,
          flexShrink: 0,
        }}
      >
        <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
            <TrustDropLogo size={40} />
            <div>
              <div style={{ fontWeight: 800, fontSize: 17 }}>TrustDrop</div>
              <WebPlatformBadge />
            </div>
          </div>

          <button
            type="button"
            className="td-btn-primary"
            style={{ width: '100%', justifyContent: 'flex-start' }}
            onClick={() => setTab('quick')}
          >
            <Bolt size={16} /> Quick Transfer
          </button>

          <nav style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            {navItems.map((item) => {
              const active = tab === item.key;
              return (
                <button
                  key={item.key}
                  type="button"
                  onClick={() => setTab(item.key)}
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'space-between',
                    border: 'none',
                    borderRadius: 14,
                    padding: '10px 12px',
                    cursor: 'pointer',
                    background: active ? 'var(--td-accent)' : 'transparent',
                    color: active ? '#FFFFFF' : 'var(--td-text-muted)',
                    fontWeight: active ? 700 : 600,
                    fontSize: 14,
                    transition: 'all 0.14s ease',
                  }}
                >
                  <span style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
                    {item.icon} {item.label}
                  </span>
                  {item.badge ? <StatusBadge label={String(item.badge)} tone="accent" /> : null}
                </button>
              );
            })}
          </nav>
        </div>

        <div
          onClick={() => setTab('settings')}
          style={{
            display: 'flex',
            alignItems: 'center',
            gap: 10,
            padding: 10,
            borderRadius: 16,
            background: 'var(--td-pill-bg)',
            cursor: 'pointer',
          }}
        >
          <AvatarCircle label={userProfile.displayName} size={36} online={wsConnected} />
          <div style={{ minWidth: 0 }}>
            <div style={{ fontWeight: 700, fontSize: 13, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
              {userProfile.displayName}
            </div>
            <div className="mono" style={{ fontSize: 11, color: 'var(--td-text-muted)' }}>
              {userProfile.username}
            </div>
          </div>
        </div>
      </aside>

      {/* Main Content */}
      <main
        style={{
          flex: 1,
          minWidth: 0,
          position: 'relative',
          zIndex: 5,
          padding: '22px 22px 96px',
          maxWidth: 920,
          margin: '0 auto',
        }}
      >
        {tab === 'home' && (
          <HomeScreen
            onOpenQuickTransfer={() => setTab('quick')}
            onSelectSendTarget={(t) => setSendTarget(t)}
            onNavigateTab={(next) => setTab(next)}
          />
        )}
        {tab === 'devices' && <DevicesScreen onSelectSendTarget={(t) => setSendTarget(t)} />}
        {tab === 'groups' && <GroupsScreen />}
        {tab === 'transfers' && <TransfersScreen />}
        {tab === 'notifications' && <NotificationsScreen />}
        {tab === 'settings' && <ProfileSettingsScreen />}
        {tab === 'quick' && (
          <QuickTransferScreen
            initialMode={initialQuickMode}
            initialQuickToken={initialQuickParam}
            onBack={() => setTab('home')}
            onTransferStarted={() => setTab('transfers')}
          />
        )}
      </main>

      {/* Mobile Floating Liquid Glass Bottom Pill Bar */}
      <nav
        className="td-glass-nav td-mobile-bottom-bar"
        style={{
          position: 'fixed',
          bottom: 14,
          left: '50%',
          transform: 'translateX(-50%)',
          zIndex: 40,
          borderRadius: 999,
          padding: '6px 10px',
          display: 'none',
          gap: 4,
        }}
      >
        {navItems.slice(0, 5).map((item) => {
          const active = tab === item.key;
          return (
            <button
              key={item.key}
              type="button"
              onClick={() => setTab(item.key)}
              style={{
                border: 'none',
                borderRadius: 999,
                padding: '8px 12px',
                cursor: 'pointer',
                background: active ? 'var(--td-accent)' : 'transparent',
                color: active ? '#FFFFFF' : 'var(--td-text-muted)',
                display: 'flex',
                alignItems: 'center',
                gap: 6,
                fontSize: 12,
                fontWeight: 700,
              }}
            >
              {item.icon}
            </button>
          );
        })}
        <button
          type="button"
          onClick={() => setTab('settings')}
          style={{
            border: 'none',
            borderRadius: 999,
            padding: '8px 12px',
            cursor: 'pointer',
            background: tab === 'settings' ? 'var(--td-accent)' : 'transparent',
            color: tab === 'settings' ? '#FFFFFF' : 'var(--td-text-muted)',
          }}
        >
          <Settings size={18} />
        </button>
      </nav>

      <SendFilesModal
        target={sendTarget}
        onClose={() => setSendTarget(null)}
        onSent={() => setTab('transfers')}
      />
      {activeTransfers.length > 0 && tab !== 'transfers' && (
        <button
          type="button"
          className="td-glass-nav"
          onClick={() => setTab('transfers')}
          style={{
            position: 'fixed',
            bottom: 76,
            right: 20,
            zIndex: 45,
            padding: '10px 16px',
            borderRadius: 999,
            border: '1px solid rgba(123, 144, 194, 0.55)',
            color: 'var(--td-text)',
            display: 'flex',
            alignItems: 'center',
            gap: 8,
            fontSize: 13,
            fontWeight: 700,
            cursor: 'pointer',
          }}
        >
          <ArrowLeftRight size={15} color="#22C55E" />
          {activeTransfers[0].direction === 'RECEIVING' ? 'Receiving' : 'Sending'}{' '}
          {activeTransfers[0].fileName} · {Math.round(activeTransfers[0].progress * 100)}%
        </button>
      )}
      <IncomingTransferModal />
      <DeletionCancelledModal />
      {toast && <ToastPill message={toast} />}
      <style>{`
        @media (max-width: 820px) {
          .td-desktop-sidebar { display: none !important; }
          .td-mobile-bottom-bar { display: flex !important; }
        }
      `}</style>
    </div>
  );
};

const ToastPill: React.FC<{ message: string }> = ({ message }) => (
  <div
    className="td-glass-nav"
    style={{
      position: 'fixed',
      top: 18,
      left: '50%',
      transform: 'translateX(-50%)',
      zIndex: 120,
      padding: '10px 18px',
      borderRadius: 999,
      fontSize: 13,
      fontWeight: 600,
      maxWidth: '90vw',
    }}
  >
    {message}
  </div>
);

export const App: React.FC = () => (
  <TrustDropProvider>
    <MainShell />
  </TrustDropProvider>
);

export default App;
