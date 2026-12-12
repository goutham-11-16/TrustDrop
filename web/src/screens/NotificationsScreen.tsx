import React from 'react';
import { Bell, CheckCheck } from 'lucide-react';
import { useTrustDrop } from '../state/TrustDropContext';
import { GlassCard } from '../components/CommonUi';

export const NotificationsScreen: React.FC = () => {
  const { notifications, markAllNotificationsRead, acceptContact, rejectContact } = useTrustDrop();

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
        <div>
          <h1 style={{ margin: 0, fontSize: 24, fontWeight: 800 }}>Notifications</h1>
          <div style={{ fontSize: 13, color: 'var(--td-text-muted)' }}>
            Friend requests, incoming drops & device security
          </div>
        </div>
        <button type="button" className="td-btn-secondary" onClick={markAllNotificationsRead}>
          <CheckCheck size={15} /> Mark all read
        </button>
      </div>

      {notifications.length === 0 ? (
        <GlassCard style={{ textAlign: 'center', padding: 28, color: 'var(--td-text-muted)' }}>
          <Bell size={26} style={{ marginBottom: 8 }} />
          <div>All caught up. Friend requests, transfer alerts, and device events appear here.</div>
        </GlassCard>
      ) : (
        <GlassCard style={{ padding: 6 }}>
          {notifications.map((n, idx) => (
            <div
              key={n.id}
              style={{
                padding: '13px 14px',
                borderTop: idx > 0 ? '1px solid var(--td-border)' : 'none',
              }}
            >
              <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 8 }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontWeight: 700, fontSize: 14 }}>
                  {n.unread && (
                    <span style={{ width: 8, height: 8, borderRadius: 999, background: 'var(--td-accent-soft)' }} />
                  )}
                  {n.title}
                </div>
                <span style={{ fontSize: 11, color: 'var(--td-text-muted)' }}>{n.timestamp}</span>
              </div>
              <div style={{ fontSize: 13, color: 'var(--td-text-muted)', marginTop: 4 }}>{n.body}</div>
              {n.kind === 'FRIEND_REQUEST' && n.relatedContactId && (
                <div style={{ display: 'flex', gap: 8, marginTop: 10 }}>
                  <button
                    type="button"
                    className="td-btn-primary"
                    style={{ padding: '6px 14px', fontSize: 12 }}
                    onClick={() => acceptContact(n.relatedContactId!)}
                  >
                    Accept
                  </button>
                  <button
                    type="button"
                    className="td-btn-secondary"
                    style={{ padding: '6px 14px', fontSize: 12 }}
                    onClick={() => rejectContact(n.relatedContactId!)}
                  >
                    Decline
                  </button>
                </div>
              )}
            </div>
          ))}
        </GlassCard>
      )}
    </div>
  );
};
