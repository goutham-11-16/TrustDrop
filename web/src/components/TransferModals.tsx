import React, { useState } from 'react';
import { CheckCircle2, FileUp, ShieldCheck, X } from 'lucide-react';
import { useTrustDrop } from '../state/TrustDropContext';
import { formatBytes } from '../lib/crypto';

export const IncomingTransferModal: React.FC = () => {
  const { incomingRequests, acceptIncomingTransfer, rejectIncomingTransfer } = useTrustDrop();
  const req = incomingRequests[0];
  if (!req) return null;

  return (
    <div
      style={{
        position: 'fixed',
        inset: 0,
        zIndex: 95,
        background: 'rgba(0,0,0,0.72)',
        backdropFilter: 'blur(12px)',
        display: 'grid',
        placeItems: 'center',
        padding: 18,
      }}
    >
      <div className="td-glass-card" style={{ width: '100%', maxWidth: 420, padding: 22 }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 10, marginBottom: 12 }}>
          <ShieldCheck size={24} color="#22C55E" />
          <div style={{ fontWeight: 800, fontSize: 18 }}>Incoming TrustDrop</div>
        </div>
        <div style={{ fontSize: 14, marginBottom: 6 }}>
          <strong>{req.senderName}</strong> ({req.senderDeviceName}) wants to send:
        </div>
        <div
          style={{
            padding: 14,
            borderRadius: 14,
            background: 'var(--td-pill-bg)',
            border: '1px solid var(--td-border)',
            marginBottom: 16,
          }}
        >
          <div style={{ fontWeight: 700, fontSize: 15, wordBreak: 'break-word' }}>{req.fileName}</div>
          <div style={{ fontSize: 12, color: 'var(--td-text-muted)', marginTop: 4 }}>
            {req.fileSizeLabel} · {req.transferPath}
          </div>
        </div>
        <div style={{ display: 'flex', gap: 10 }}>
          <button
            type="button"
            className="td-btn-secondary"
            style={{ flex: 1 }}
            onClick={() => rejectIncomingTransfer(req)}
          >
            Decline
          </button>
          <button
            type="button"
            className="td-btn-primary"
            style={{ flex: 1 }}
            onClick={() => acceptIncomingTransfer(req)}
          >
            Accept & Save
          </button>
        </div>
      </div>
    </div>
  );
};

export const DeletionCancelledModal: React.FC = () => {
  const { deletionCancelledInfo, dismissDeletionCancelledInfo } = useTrustDrop();
  if (!deletionCancelledInfo) return null;

  return (
    <div
      style={{
        position: 'fixed',
        inset: 0,
        zIndex: 98,
        background: 'rgba(0,0,0,0.72)',
        backdropFilter: 'blur(12px)',
        display: 'grid',
        placeItems: 'center',
        padding: 18,
      }}
    >
      <div className="td-glass-card" style={{ width: '100%', maxWidth: 420, padding: 22 }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 10, marginBottom: 12 }}>
          <CheckCircle2 size={24} color="#22C55E" />
          <div style={{ fontWeight: 800, fontSize: 18 }}>Account Deletion Terminated</div>
        </div>
        <p style={{ margin: '0 0 16px', fontSize: 14, lineHeight: 1.5, color: 'var(--td-text-muted)' }}>
          Welcome back! Because you logged in within the 30-day grace period, your scheduled account deletion has been automatically cancelled and all your data, trusted contacts, and groups remain intact.
        </p>
        <button type="button" className="td-btn-primary" style={{ width: '100%' }} onClick={dismissDeletionCancelledInfo}>
          Continue to TrustDrop
        </button>
      </div>
    </div>
  );
};

export interface SendTarget {
  deviceId: string;
  deviceName: string;
  peerName: string;
  peerUsername: string;
}

export const SendFilesModal: React.FC<{
  target: SendTarget | null;
  onClose: () => void;
  onSent?: () => void;
}> = ({ target, onClose, onSent }) => {
  const { sendFilesToDevice } = useTrustDrop();
  const [files, setFiles] = useState<File[]>([]);
  const [sending, setSending] = useState(false);

  if (!target) return null;

  const handleSend = () => {
    if (files.length === 0 || sending) return;
    setSending(true);
    const chosen = [...files];
    setFiles([]);
    onSent?.();
    onClose();
    void sendFilesToDevice(target, chosen).finally(() => setSending(false));
  };

  return (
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
      <div className="td-glass-card" style={{ width: '100%', maxWidth: 440, padding: 22 }}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', marginBottom: 12 }}>
          <div>
            <div style={{ fontWeight: 800, fontSize: 17 }}>Send to {target.peerName}</div>
            <div style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>
              {target.deviceName} · {target.peerUsername}
            </div>
          </div>
          <button type="button" className="td-btn-secondary" style={{ padding: 7 }} onClick={onClose}>
            <X size={16} />
          </button>
        </div>

        <label
          style={{
            display: 'block',
            border: '2px dashed var(--td-border)',
            borderRadius: 16,
            padding: 20,
            textAlign: 'center',
            cursor: 'pointer',
            background: 'var(--td-pill-bg)',
            marginBottom: 14,
          }}
        >
          <FileUp size={24} color="#7B90C2" />
          <div style={{ fontWeight: 600, fontSize: 14, marginTop: 6 }}>Choose files to send</div>
          <input
            type="file"
            multiple
            hidden
            onChange={(e) => setFiles(Array.from(e.target.files || []))}
          />
        </label>

        {files.length > 0 && (
          <div style={{ maxHeight: 160, overflowY: 'auto', display: 'flex', flexDirection: 'column', gap: 6, marginBottom: 14 }}>
            {files.map((f, i) => (
              <div key={`${f.name}-${i}`} style={{ fontSize: 12, display: 'flex', justifyContent: 'space-between' }}>
                <span style={{ overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap', maxWidth: 280 }}>{f.name}</span>
                <span style={{ color: 'var(--td-text-muted)' }}>{formatBytes(f.size)}</span>
              </div>
            ))}
          </div>
        )}

        <button
          type="button"
          className="td-btn-primary"
          style={{ width: '100%' }}
          disabled={files.length === 0 || sending}
          onClick={handleSend}
        >
          {sending ? 'Starting transfer...' : `Send ${files.length} File${files.length === 1 ? '' : 's'}`}
        </button>
      </div>
    </div>
  );
};
