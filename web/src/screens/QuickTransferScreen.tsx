import React, { useEffect, useState } from 'react';
import {
  ArrowLeft,
  Bolt,
  Check,
  Copy,
  FileUp,
  FolderOpen,
  QrCode,
  RefreshCw,
  ScanLine,
  Send,
  Trash2,
} from 'lucide-react';
import { useTrustDrop } from '../state/TrustDropContext';
import { GlassCard, StatusBadge } from '../components/CommonUi';
import { QrCodeBox, QrScannerModal } from '../components/QrComponents';
import { ActiveTransfersSection } from './TransfersScreen';
import { formatBytes } from '../lib/crypto';
import { buildStoreZipFile, extractDroppedFilesOrFolders } from '../lib/zipStream';
import { QuickDropPeer, QuickDropSession } from '../types/trustdrop';

interface QuickTransferProps {
  initialMode?: 'send' | 'receive' | null;
  initialQuickToken?: string | null;
  onBack?: () => void;
  onTransferStarted?: () => void;
}

export const QuickTransferScreen: React.FC<QuickTransferProps> = ({
  initialMode = null,
  initialQuickToken = null,
  onBack,
  onTransferStarted,
}) => {
  const {
    isSignedIn,
    activeTransfers,
    quickSession,
    generateQuickDropSession,
    createQuickSendSession,
    requestQuickSendDownload,
    resolveQuickDropSession,
    sendFilesToDevice,
    showToast,
  } = useTrustDrop();

  const [mode, setMode] = useState<'send' | 'receive' | null>(initialMode || (initialQuickToken ? 'send' : null));
  const [files, setFiles] = useState<File[]>([]);
  const [tokenInput, setTokenInput] = useState(initialQuickToken || '');
  const [resolvedPeer, setResolvedPeer] = useState<QuickDropPeer | null>(null);
  const [quickSendSession, setQuickSendSession] = useState<QuickDropSession | null>(null);
  const [showScanner, setShowScanner] = useState(false);
  const [busy, setBusy] = useState(false);
  const [copied, setCopied] = useState(false);
  const [copiedPhrase, setCopiedPhrase] = useState(false);
  const [dragOver, setDragOver] = useState(false);

  useEffect(() => {
    if (mode === 'receive' && !initialQuickToken) {
      generateQuickDropSession().catch((e) => showToast((e as Error).message));
    }
  }, [mode, initialQuickToken, generateQuickDropSession, showToast]);

  useEffect(() => {
    if (initialQuickToken) {
      resolveQuickDropSession(initialQuickToken)
        .then((peer) => {
          setResolvedPeer(peer);
          if (peer.role === 'send') setMode('receive');
        })
        .catch((e) => showToast((e as Error).message));
    }
  }, [initialQuickToken, resolveQuickDropSession, showToast]);

  const handleResolve = async (raw: string) => {
    setBusy(true);
    try {
      const peer = await resolveQuickDropSession(raw);
      setResolvedPeer(peer);
      setTokenInput(raw);
      if (peer.role === 'send') {
        setMode('receive');
      }
    } catch (e) {
      showToast((e as Error).message || 'Could not resolve Quick Transfer session');
    } finally {
      setBusy(false);
    }
  };

  const handleCreateQuickSendLink = async () => {
    if (files.length === 0) return;
    setBusy(true);
    try {
      const session = await createQuickSendSession(files);
      setQuickSendSession(session);
      showToast('Shareable Quick Send link & room phrase ready');
    } catch (e) {
      showToast((e as Error).message || 'Could not create Quick Send link');
    } finally {
      setBusy(false);
    }
  };

  const handlePullQuickSend = async () => {
    if (!resolvedPeer) return;
    setBusy(true);
    try {
      await requestQuickSendDownload(resolvedPeer);
    } catch (e) {
      showToast((e as Error).message || 'Could not request files');
    } finally {
      setBusy(false);
    }
  };

  const handleStartSend = async () => {
    if (!resolvedPeer || files.length === 0) return;
    setBusy(true);
    const sendPromise = sendFilesToDevice(
      {
        deviceId: resolvedPeer.deviceId,
        deviceName: resolvedPeer.deviceName,
        peerName: resolvedPeer.displayName,
        peerUsername: resolvedPeer.username,
        quickToken: resolvedPeer.quickToken,
      },
      files,
    );
    onTransferStarted?.();
    try {
      await sendPromise;
    } finally {
      setBusy(false);
    }
  };

  const shareWebUrl = quickSession
    ? `${window.location.origin}${window.location.pathname}?quick=${encodeURIComponent(quickSession.quickToken)}`
    : '';
  const shareSendUrl = quickSendSession
    ? `${window.location.origin}${window.location.pathname}?quick-send=${encodeURIComponent(quickSendSession.quickToken)}`
    : '';

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 10 }}>
        <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
          {(mode !== null || onBack) && (
            <button
              type="button"
              className="td-btn-secondary"
              style={{ padding: '8px 12px' }}
              onClick={() => {
                if (mode !== null && !initialMode) {
                  setMode(null);
                } else {
                  onBack?.();
                }
              }}
            >
              <ArrowLeft size={16} /> Back
            </button>
          )}
          <div>
            <h1 style={{ margin: 0, fontSize: 24, fontWeight: 800, letterSpacing: '-0.02em' }}>Quick Transfer</h1>
            <div style={{ fontSize: 13, color: 'var(--td-text-muted)' }}>
              {isSignedIn
                ? 'One-time encrypted drop with anyone nearby or online'
                : 'Guest Quick Mode · Transfer instantly without creating an account'}
            </div>
          </div>
        </div>
        {!isSignedIn && <StatusBadge label="Guest Mode" tone="accent" />}
      </div>

      {mode === null && (
        <div style={{ display: 'grid', gridTemplateColumns: 'repeat(auto-fit, minmax(230px, 1fr))', gap: 14 }}>
          <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
              <div style={{ width: 42, height: 42, borderRadius: 14, background: 'rgba(72,89,130,0.28)', display: 'grid', placeItems: 'center' }}>
                <Send size={20} color="#7B90C2" />
              </div>
              <div>
                <div style={{ fontWeight: 700, fontSize: 16 }}>Send Files</div>
                <div style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>Pick files & scan receiver QR</div>
              </div>
            </div>
            <button type="button" className="td-btn-primary" onClick={() => setMode('send')}>
              Choose Files to Send
            </button>
          </GlassCard>

          <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
            <div style={{ display: 'flex', alignItems: 'center', gap: 10 }}>
              <div style={{ width: 42, height: 42, borderRadius: 14, background: 'rgba(34,197,94,0.16)', display: 'grid', placeItems: 'center' }}>
                <QrCode size={20} color="#22C55E" />
              </div>
              <div>
                <div style={{ fontWeight: 700, fontSize: 16 }}>Receive Files</div>
                <div style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>Show QR or share temporary link</div>
              </div>
            </div>
            <button type="button" className="td-btn-secondary" onClick={() => setMode('receive')}>
              Show Receive QR
            </button>
          </GlassCard>
        </div>
      )}

      {mode === 'send' && (
        <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 14 }}>
          <div
            onDragOver={(e) => {
              e.preventDefault();
              setDragOver(true);
            }}
            onDragLeave={() => setDragOver(false)}
            onDrop={async (e) => {
              e.preventDefault();
              setDragOver(false);
              const dropped = await extractDroppedFilesOrFolders(e.dataTransfer);
              if (dropped.length) {
                setFiles((prev) => [...prev, ...dropped]);
                setQuickSendSession(null);
              }
            }}
            style={{
              border: `2px dashed ${dragOver ? 'var(--td-accent-soft)' : 'var(--td-border)'}`,
              borderRadius: 18,
              padding: 24,
              textAlign: 'center',
              background: dragOver ? 'rgba(72,89,130,0.14)' : 'var(--td-pill-bg)',
            }}
          >
            <FileUp size={28} color="#7B90C2" style={{ marginBottom: 8 }} />
            <div style={{ fontWeight: 700, fontSize: 15 }}>Drag & drop files or folders here</div>
            <div style={{ fontSize: 12, color: 'var(--td-text-muted)', marginBottom: 14 }}>
              Folders auto-zip on the fly · Streamed P2P with SHA-256 verification
            </div>
            <div style={{ display: 'flex', justifyContent: 'center', gap: 10, flexWrap: 'wrap' }}>
              <label className="td-btn-primary" style={{ cursor: 'pointer' }}>
                <FolderOpen size={16} /> Pick Files
                <input
                  type="file"
                  multiple
                  hidden
                  onChange={(e) => {
                    const picked = Array.from(e.target.files || []);
                    if (picked.length) {
                      setFiles((prev) => [...prev, ...picked]);
                      setQuickSendSession(null);
                    }
                  }}
                />
              </label>
              <label className="td-btn-secondary" style={{ cursor: 'pointer' }}>
                <FolderOpen size={16} /> Pick Folder (Auto-Zip)
                <input
                  type="file"
                  // @ts-expect-error webkitdirectory is supported in Chromium/Firefox/Safari
                  webkitdirectory=""
                  directory=""
                  multiple
                  hidden
                  onChange={async (e) => {
                    const picked = Array.from(e.target.files || []);
                    if (!picked.length) return;
                    const firstRel = (picked[0] as File & { webkitRelativePath?: string }).webkitRelativePath || '';
                    const folderName = firstRel.split('/')[0] || 'folder';
                    const entries = picked.map((f) => ({
                      path: (f as File & { webkitRelativePath?: string }).webkitRelativePath || f.name,
                      file: f,
                    }));
                    const zipFile = await buildStoreZipFile(entries, folderName);
                    setFiles((prev) => [...prev, zipFile]);
                    setQuickSendSession(null);
                  }}
                />
              </label>
            </div>
          </div>

          {files.length > 0 && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
              {files.map((f, i) => (
                <div
                  key={`${f.name}-${i}`}
                  style={{
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'space-between',
                    padding: '10px 12px',
                    borderRadius: 12,
                    background: 'var(--td-pill-bg)',
                  }}
                >
                  <div>
                    <div style={{ fontWeight: 600, fontSize: 13 }}>{f.name}</div>
                    <div style={{ fontSize: 11, color: 'var(--td-text-muted)' }}>{formatBytes(f.size)}</div>
                  </div>
                  <button
                    type="button"
                    className="td-btn-secondary"
                    style={{ padding: 6 }}
                    onClick={() => {
                      setFiles((prev) => prev.filter((_, idx) => idx !== i));
                      setQuickSendSession(null);
                    }}
                  >
                    <Trash2 size={14} />
                  </button>
                </div>
              ))}
              <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', alignItems: 'center' }}>
                <button
                  type="button"
                  className="td-btn-primary"
                  disabled={busy}
                  onClick={handleCreateQuickSendLink}
                >
                  <QrCode size={16} /> {quickSendSession ? 'Refresh Share Link & Phrase' : 'Create Shareable Link & Phrase'}
                </button>
                <span style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>
                  Or pair with a receiver below
                </span>
              </div>
            </div>
          )}

          {quickSendSession && (
            <div
              style={{
                padding: 16,
                borderRadius: 16,
                background: 'rgba(59, 130, 246, 0.12)',
                border: '1px solid rgba(96, 165, 250, 0.35)',
                display: 'flex',
                flexDirection: 'column',
                alignItems: 'center',
                gap: 12,
                textAlign: 'center',
              }}
            >
              <QrCodeBox value={shareSendUrl} size={180} />
              {quickSendSession.roomPhrase && (
                <div style={{ fontFamily: 'var(--td-mono, monospace)', fontSize: 16, fontWeight: 700, letterSpacing: '0.02em' }}>
                  {quickSendSession.roomPhrase}
                </div>
              )}
              <div style={{ fontSize: 12, color: 'var(--td-text-muted)', maxWidth: 440 }}>
                Share this link or room phrase with the receiver. Keep this tab open until the transfer finishes.
              </div>
              <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', justifyContent: 'center' }}>
                <button
                  type="button"
                  className="td-btn-primary"
                  onClick={() => {
                    navigator.clipboard.writeText(shareSendUrl);
                    setCopied(true);
                    setTimeout(() => setCopied(false), 2000);
                    showToast('Shareable download link copied');
                  }}
                >
                  {copied ? <Check size={15} /> : <Copy size={15} />}
                  Copy Download Link
                </button>
                {quickSendSession.roomPhrase && (
                  <button
                    type="button"
                    className="td-btn-secondary"
                    onClick={() => {
                      navigator.clipboard.writeText(quickSendSession.roomPhrase!);
                      setCopiedPhrase(true);
                      setTimeout(() => setCopiedPhrase(false), 2000);
                      showToast('Room phrase copied');
                    }}
                  >
                    {copiedPhrase ? <Check size={15} /> : <Copy size={15} />}
                    Copy Phrase
                  </button>
                )}
              </div>
            </div>
          )}

          <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap' }}>
            <input
              className="td-input"
              style={{ flex: 1, minWidth: 200 }}
              placeholder="Paste link, token, or room phrase (e.g. 42-amber-falcon-orbit)"
              value={tokenInput}
              onChange={(e) => setTokenInput(e.target.value)}
            />
            <button
              type="button"
              className="td-btn-secondary"
              onClick={() => setShowScanner(true)}
            >
              <ScanLine size={16} /> Scan QR
            </button>
            <button
              type="button"
              className="td-btn-secondary"
              disabled={!tokenInput.trim() || busy}
              onClick={() => handleResolve(tokenInput)}
            >
              Find Receiver
            </button>
          </div>

          {resolvedPeer && (
            <div
              style={{
                padding: 14,
                borderRadius: 16,
                background: 'rgba(34, 197, 94, 0.12)',
                border: '1px solid rgba(34, 197, 94, 0.3)',
                display: 'flex',
                alignItems: 'center',
                justifyContent: 'space-between',
                gap: 12,
                flexWrap: 'wrap',
              }}
            >
              <div>
                <div style={{ fontWeight: 700, fontSize: 14 }}>
                  Ready: {resolvedPeer.displayName} ({resolvedPeer.deviceName})
                </div>
                <div style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>
                  {resolvedPeer.username} · {resolvedPeer.isOnline ? 'Online' : 'Waiting to wake'}
                </div>
              </div>
              <button
                type="button"
                className="td-btn-primary"
                disabled={files.length === 0 || busy}
                onClick={handleStartSend}
              >
                <Bolt size={16} /> Send {files.length} File{files.length === 1 ? '' : 's'}
              </button>
            </div>
          )}
        </GlassCard>
      )}

      {mode === 'receive' && (
        <GlassCard style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', gap: 14, textAlign: 'center' }}>
          {resolvedPeer?.role === 'send' ? (
            <>
              <div style={{ fontWeight: 800, fontSize: 18 }}>
                Ready to Download from {resolvedPeer.displayName}
              </div>
              <div style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>
                {resolvedPeer.deviceName} · {resolvedPeer.isOnline ? 'Sender online' : 'Waiting for sender'}
              </div>
              {resolvedPeer.fileSummary && resolvedPeer.fileSummary.length > 0 && (
                <div style={{ width: '100%', maxWidth: 460, display: 'flex', flexDirection: 'column', gap: 6, textAlign: 'left' }}>
                  {resolvedPeer.fileSummary.map((f, idx) => (
                    <div
                      key={`${f.name}-${idx}`}
                      style={{
                        display: 'flex',
                        justifyContent: 'space-between',
                        padding: '8px 12px',
                        borderRadius: 10,
                        background: 'var(--td-pill-bg)',
                        fontSize: 13,
                      }}
                    >
                      <span style={{ fontWeight: 600 }}>{f.name}</span>
                      <span style={{ color: 'var(--td-text-muted)' }}>{formatBytes(f.sizeBytes)}</span>
                    </div>
                  ))}
                </div>
              )}
              <button
                type="button"
                className="td-btn-primary"
                disabled={busy}
                onClick={handlePullQuickSend}
              >
                <Bolt size={16} /> Download {resolvedPeer.fileSummary?.length || ''} File{resolvedPeer.fileSummary?.length === 1 ? '' : 's'}
              </button>
            </>
          ) : quickSession ? (
            <>
              <QrCodeBox value={shareWebUrl || quickSession.qrPayload} size={210} />
              <div style={{ fontWeight: 700, fontSize: 16 }}>
                Scan from TrustDrop Phone / Web / Desktop
              </div>
              {quickSession.roomPhrase && (
                <div style={{ fontFamily: 'var(--td-mono, monospace)', fontSize: 15, fontWeight: 700 }}>
                  Room Phrase: {quickSession.roomPhrase}
                </div>
              )}
              <div style={{ fontSize: 12, color: 'var(--td-text-muted)', maxWidth: 420 }}>
                Keep this page open to accept incoming files, or enter a sender&apos;s room phrase below.
              </div>
              <div style={{ display: 'flex', gap: 8, flexWrap: 'wrap', justifyContent: 'center' }}>
                <button
                  type="button"
                  className="td-btn-secondary"
                  onClick={() => {
                    navigator.clipboard.writeText(shareWebUrl || quickSession.qrPayload);
                    setCopied(true);
                    setTimeout(() => setCopied(false), 2000);
                    showToast('Quick Transfer link copied');
                  }}
                >
                  {copied ? <Check size={15} /> : <Copy size={15} />}
                  Copy Web Link
                </button>
                {quickSession.roomPhrase && (
                  <button
                    type="button"
                    className="td-btn-secondary"
                    onClick={() => {
                      navigator.clipboard.writeText(quickSession.roomPhrase!);
                      setCopiedPhrase(true);
                      setTimeout(() => setCopiedPhrase(false), 2000);
                      showToast('Room phrase copied');
                    }}
                  >
                    {copiedPhrase ? <Check size={15} /> : <Copy size={15} />}
                    Copy Phrase
                  </button>
                )}
                <button
                  type="button"
                  className="td-btn-secondary"
                  onClick={() => generateQuickDropSession().catch(() => {})}
                >
                  <RefreshCw size={15} /> Refresh QR
                </button>
              </div>
              <div style={{ display: 'flex', gap: 8, width: '100%', maxWidth: 460, marginTop: 6 }}>
                <input
                  className="td-input"
                  style={{ flex: 1 }}
                  placeholder="Enter sender room phrase or ?quick-send= link"
                  value={tokenInput}
                  onChange={(e) => setTokenInput(e.target.value)}
                />
                <button
                  type="button"
                  className="td-btn-secondary"
                  disabled={!tokenInput.trim() || busy}
                  onClick={() => handleResolve(tokenInput)}
                >
                  Connect
                </button>
              </div>
            </>
          ) : (
            <div className="td-skeleton" style={{ width: 210, height: 210 }} />
          )}
        </GlassCard>
      )}

      {activeTransfers.length > 0 && <ActiveTransfersSection />}

      {showScanner && (
        <QrScannerModal
          title="Scan Quick Transfer QR"
          onClose={() => setShowScanner(false)}
          onScan={(val) => {
            setShowScanner(false);
            handleResolve(val);
          }}
        />
      )}
    </div>
  );
};
