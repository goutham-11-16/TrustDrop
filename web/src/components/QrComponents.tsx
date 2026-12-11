import React, { useEffect, useRef, useState } from 'react';
import QRCode from 'qrcode';
import jsQR from 'jsqr';
import { Camera, X } from 'lucide-react';

export const QrCodeBox: React.FC<{ value: string; size?: number }> = ({ value, size = 196 }) => {
  const [src, setSrc] = useState<string>('');

  useEffect(() => {
    let alive = true;
    QRCode.toDataURL(value || 'trustdrop://empty', {
      width: size * 2,
      margin: 2,
      color: { dark: '#0F172A', light: '#FFFFFF' },
    })
      .then((url) => {
        if (alive) setSrc(url);
      })
      .catch(() => {});
    return () => {
      alive = false;
    };
  }, [value, size]);

  return (
    <div
      style={{
        width: size,
        height: size,
        padding: 10,
        borderRadius: 18,
        background: '#FFFFFF',
        display: 'grid',
        placeItems: 'center',
        boxShadow: '0 8px 24px rgba(0,0,0,0.22)',
      }}
    >
      {src ? (
        <img src={src} alt="TrustDrop QR" style={{ width: '100%', height: '100%', borderRadius: 10 }} />
      ) : (
        <div className="td-skeleton" style={{ width: '100%', height: '100%' }} />
      )}
    </div>
  );
};

export const QrScannerModal: React.FC<{
  title?: string;
  onScan: (value: string) => void;
  onClose: () => void;
}> = ({ title = 'Scan TrustDrop QR', onScan, onClose }) => {
  const videoRef = useRef<HTMLVideoElement | null>(null);
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [manual, setManual] = useState('');

  useEffect(() => {
    let stream: MediaStream | null = null;
    let rafId = 0;
    let cancelled = false;

    const start = async () => {
      try {
        stream = await navigator.mediaDevices.getUserMedia({
          video: { facingMode: 'environment' },
        });
        if (cancelled) {
          stream.getTracks().forEach((t) => t.stop());
          return;
        }
        if (videoRef.current) {
          videoRef.current.srcObject = stream;
          await videoRef.current.play();
        }
        const tick = () => {
          if (cancelled) return;
          const v = videoRef.current;
          const c = canvasRef.current;
          if (v && c && v.readyState >= 2) {
            c.width = v.videoWidth;
            c.height = v.videoHeight;
            const ctx = c.getContext('2d');
            if (ctx) {
              ctx.drawImage(v, 0, 0, c.width, c.height);
              const img = ctx.getImageData(0, 0, c.width, c.height);
              const code = jsQR(img.data, img.width, img.height);
              if (code?.data) {
                onScan(code.data);
                return;
              }
            }
          }
          rafId = requestAnimationFrame(tick);
        };
        rafId = requestAnimationFrame(tick);
      } catch {
        setError('Camera permission denied or no webcam available. Paste the QR link or code below.');
      }
    };

    start();
    return () => {
      cancelled = true;
      if (rafId) cancelAnimationFrame(rafId);
      stream?.getTracks().forEach((t) => t.stop());
    };
  }, [onScan]);

  return (
    <div
      style={{
        position: 'fixed',
        inset: 0,
        zIndex: 90,
        background: 'rgba(0,0,0,0.72)',
        backdropFilter: 'blur(10px)',
        display: 'grid',
        placeItems: 'center',
        padding: 18,
      }}
    >
      <div className="td-glass-card" style={{ width: '100%', maxWidth: 420, padding: 20 }}>
        <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', marginBottom: 14 }}>
          <div style={{ display: 'flex', alignItems: 'center', gap: 8, fontWeight: 700, fontSize: 16 }}>
            <Camera size={18} />
            {title}
          </div>
          <button type="button" className="td-btn-secondary" style={{ padding: 8 }} onClick={onClose}>
            <X size={16} />
          </button>
        </div>

        {!error ? (
          <div style={{ position: 'relative', borderRadius: 16, overflow: 'hidden', background: '#000', aspectRatio: '4/3' }}>
            <video ref={videoRef} muted playsInline style={{ width: '100%', height: '100%', objectFit: 'cover' }} />
            <canvas ref={canvasRef} style={{ display: 'none' }} />
          </div>
        ) : (
          <div
            style={{
              padding: 14,
              borderRadius: 14,
              background: 'rgba(245, 158, 11, 0.14)',
              color: '#F59E0B',
              fontSize: 13,
            }}
          >
            {error}
          </div>
        )}

        <div style={{ marginTop: 14, display: 'flex', gap: 8 }}>
          <input
            className="td-input"
            placeholder="Paste trustdrop:// link or code..."
            value={manual}
            onChange={(e) => setManual(e.target.value)}
          />
          <button
            type="button"
            className="td-btn-primary"
            disabled={!manual.trim()}
            onClick={() => onScan(manual.trim())}
          >
            Use
          </button>
        </div>
      </div>
    </div>
  );
};
