import React, { useState } from 'react';
import {
  ArrowDownLeft,
  ArrowUpRight,
  CheckCircle2,
  Pause,
  Play,
  ShieldAlert,
  X,
} from 'lucide-react';
import { useTrustDrop } from '../state/TrustDropContext';
import { GlassCard, StatusBadge } from '../components/CommonUi';
import { formatBytes } from '../lib/crypto';
import { TransferHistoryItem } from '../types/trustdrop';

export const ActiveTransfersSection: React.FC = () => {
  const { activeTransfers, togglePauseTransfer, cancelTransfer } = useTrustDrop();

  return (
    <div>
      <div style={{ fontWeight: 700, fontSize: 13, color: 'var(--td-text-muted)', marginBottom: 8 }}>
        Active ({activeTransfers.length})
      </div>
      {activeTransfers.length === 0 ? (
        <GlassCard style={{ fontSize: 13, color: 'var(--td-text-muted)' }}>
          No active transfers right now.
        </GlassCard>
      ) : (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
          {activeTransfers.map((t) => (
            <GlassCard key={t.transferId} style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10 }}>
                <div style={{ display: 'flex', alignItems: 'center', gap: 10, minWidth: 0 }}>
                  {t.direction === 'SENDING' ? (
                    <ArrowUpRight size={18} color="#7B90C2" style={{ flexShrink: 0 }} />
                  ) : (
                    <ArrowDownLeft size={18} color="#22C55E" style={{ flexShrink: 0 }} />
                  )}
                  <div style={{ minWidth: 0 }}>
                    <div style={{ fontWeight: 700, fontSize: 14, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                      {t.fileName}
                    </div>
                    <div style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>
                      {t.direction === 'SENDING' ? 'To' : 'From'} {t.peerName} ({t.deviceName}) · {t.path}
                    </div>
                  </div>
                </div>
                <StatusBadge
                  label={t.state}
                  tone={t.state === 'COMPLETED' ? 'online' : t.state === 'PAUSED' ? 'warn' : 'accent'}
                />
              </div>

              <div style={{ height: 7, borderRadius: 999, background: 'var(--td-surface-high)', overflow: 'hidden' }}>
                <div
                  style={{
                    width: `${Math.round(t.progress * 100)}%`,
                    height: '100%',
                    background: 'linear-gradient(90deg, var(--td-accent), var(--td-accent-soft))',
                    transition: 'width 0.12s ease',
                  }}
                />
              </div>

              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', fontSize: 12, color: 'var(--td-text-muted)', flexWrap: 'wrap', gap: 8 }}>
                <span>
                  {Math.round(t.progress * 100)}% · {formatBytes(t.transferredBytes)} / {t.fileSizeLabel} · {t.speedLabel} · ETA {t.etaLabel}
                </span>
                <div style={{ display: 'flex', gap: 6 }}>
                  {(t.state === 'TRANSFERRING' || t.state === 'PAUSED') && (
                    <button
                      type="button"
                      className="td-btn-secondary"
                      style={{ padding: '6px 10px', fontSize: 12 }}
                      onClick={() => togglePauseTransfer(t.transferId)}
                    >
                      {t.state === 'PAUSED' ? <Play size={13} /> : <Pause size={13} />}
                      {t.state === 'PAUSED' ? 'Resume' : 'Pause'}
                    </button>
                  )}
                  {(t.state === 'TRANSFERRING' || t.state === 'PAUSED') && (
                    <button
                      type="button"
                      className="td-btn-danger"
                      style={{ padding: '6px 10px', fontSize: 12 }}
                      onClick={() => cancelTransfer(t.transferId)}
                    >
                      <X size={13} /> Cancel
                    </button>
                  )}
                </div>
              </div>
            </GlassCard>
          ))}
        </div>
      )}
    </div>
  );
};

export const TransfersScreen: React.FC = () => {
  const { history } = useTrustDrop();
  const [selectedHistory, setSelectedHistory] = useState<TransferHistoryItem | null>(null);

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      <div>
        <h1 style={{ margin: 0, fontSize: 24, fontWeight: 800 }}>Transfers</h1>
        <div style={{ fontSize: 13, color: 'var(--td-text-muted)' }}>
          Active streams, pause/resume controls & SHA-256 verified history
        </div>
      </div>

      {/* Active */}
      <ActiveTransfersSection />

      {/* History */}
      <div>
        <div style={{ fontWeight: 700, fontSize: 13, color: 'var(--td-text-muted)', marginBottom: 8 }}>
          Transfer History ({history.length})
        </div>
        {history.length === 0 ? (
          <GlassCard style={{ fontSize: 13, color: 'var(--td-text-muted)' }}>
            Completed, failed, or cancelled transfers will appear here (metadata only — no file bytes stored on server).
          </GlassCard>
        ) : (
          <GlassCard style={{ padding: 6 }}>
            {history.map((h, idx) => (
              <div
                key={h.transferId}
                className="td-row-hover"
                onClick={() => setSelectedHistory(h)}
                style={{
                  display: 'flex',
                  alignItems: 'center',
                  justifyContent: 'space-between',
                  gap: 10,
                  padding: '12px 14px',
                  borderTop: idx > 0 ? '1px solid var(--td-border)' : 'none',
                  borderRadius: 14,
                }}
              >
                <div style={{ display: 'flex', alignItems: 'center', gap: 10, minWidth: 0 }}>
                  {h.direction === 'SENDING' ? (
                    <ArrowUpRight size={17} color="#7B90C2" />
                  ) : (
                    <ArrowDownLeft size={17} color="#22C55E" />
                  )}
                  <div style={{ minWidth: 0 }}>
                    <div style={{ fontWeight: 700, fontSize: 14, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                      {h.fileName}
                    </div>
                    <div style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>
                      {h.peerName} · {h.deviceName} · {h.fileSizeLabel} · {h.timestamp}
                    </div>
                  </div>
                </div>
                <div style={{ display: 'flex', alignItems: 'center', gap: 8 }}>
                  {h.sha256Verified ? (
                    <CheckCircle2 size={16} color="#22C55E" />
                  ) : (
                    <ShieldAlert size={16} color="#F59E0B" />
                  )}
                  <StatusBadge
                    label={h.state}
                    tone={h.state === 'COMPLETED' ? 'online' : h.state === 'CANCELLED' ? 'warn' : 'error'}
                  />
                </div>
              </div>
            ))}
          </GlassCard>
        )}
      </div>

      {/* History Detail Modal */}
      {selectedHistory && (
        <div
          style={{
            position: 'fixed',
            inset: 0,
            zIndex: 92,
            background: 'rgba(0,0,0,0.72)',
            backdropFilter: 'blur(12px)',
            display: 'grid',
            placeItems: 'center',
            padding: 18,
          }}
        >
          <div className="td-glass-card" style={{ width: '100%', maxWidth: 440, padding: 22, display: 'flex', flexDirection: 'column', gap: 12 }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <div style={{ fontWeight: 800, fontSize: 17 }}>Transfer Details</div>
              <button type="button" className="td-btn-secondary" style={{ padding: 7 }} onClick={() => setSelectedHistory(null)}>
                <X size={16} />
              </button>
            </div>
            <div style={{ fontSize: 15, fontWeight: 700, wordBreak: 'break-word' }}>{selectedHistory.fileName}</div>
            <div style={{ display: 'grid', gridTemplateColumns: '120px 1fr', gap: '8px 10px', fontSize: 13 }}>
              <span style={{ color: 'var(--td-text-muted)' }}>Direction</span>
              <span>{selectedHistory.direction}</span>
              <span style={{ color: 'var(--td-text-muted)' }}>Peer</span>
              <span>{selectedHistory.peerName} ({selectedHistory.deviceName})</span>
              <span style={{ color: 'var(--td-text-muted)' }}>Size</span>
              <span>{selectedHistory.fileSizeLabel}</span>
              <span style={{ color: 'var(--td-text-muted)' }}>Transport Path</span>
              <span>{selectedHistory.path}</span>
              <span style={{ color: 'var(--td-text-muted)' }}>Integrity</span>
              <span>{selectedHistory.sha256Verified ? 'SHA-256 Verified' : 'Unverified'}</span>
              <span style={{ color: 'var(--td-text-muted)' }}>Timestamp</span>
              <span>{selectedHistory.timestamp}</span>
              {selectedHistory.sha256Hash && (
                <>
                  <span style={{ color: 'var(--td-text-muted)' }}>SHA-256</span>
                  <span className="mono" style={{ fontSize: 11, wordBreak: 'break-all' }}>{selectedHistory.sha256Hash}</span>
                </>
              )}
            </div>
          </div>
        </div>
      )}
    </div>
  );
};
