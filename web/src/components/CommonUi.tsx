import React from 'react';
import { Globe, Monitor, Smartphone, Tv } from 'lucide-react';
import { DeviceType } from '../types/trustdrop';

export const MeshBackground: React.FC<{ subtle?: boolean }> = ({ subtle = false }) => (
  <div className="td-mesh-bg" style={{ opacity: subtle ? 0.5 : 1 }}>
    <div
      className="td-mesh-blob"
      style={{
        width: 520,
        height: 520,
        top: -160,
        left: -120,
        background: 'radial-gradient(circle, #485982 0%, transparent 70%)',
      }}
    />
    <div
      className="td-mesh-blob"
      style={{
        width: 460,
        height: 460,
        bottom: -140,
        right: -100,
        animationDelay: '-5s',
        background: 'radial-gradient(circle, #334061 0%, transparent 70%)',
      }}
    />
    <div
      className="td-mesh-blob"
      style={{
        width: 340,
        height: 340,
        top: '38%',
        right: '24%',
        animationDelay: '-9s',
        background: 'radial-gradient(circle, #7B90C2 0%, transparent 72%)',
        opacity: 0.22,
      }}
    />
  </div>
);

export const TrustDropLogo: React.FC<{ size?: number }> = ({ size = 44 }) => (
  <div
    style={{
      width: size,
      height: size,
      borderRadius: Math.round(size * 0.28),
      background: 'linear-gradient(145deg, #485982 0%, #27324D 100%)',
      border: '1px solid rgba(255,255,255,0.2)',
      display: 'grid',
      placeItems: 'center',
      boxShadow: '0 10px 26px rgba(72, 89, 130, 0.35)',
      flexShrink: 0,
    }}
  >
    <svg width={size * 0.56} height={size * 0.56} viewBox="0 0 24 24" fill="none">
      <path
        d="M12 2.5C12 2.5 6 9.2 6 14.1C6 17.5 8.69 20.25 12 20.25C15.31 20.25 18 17.5 18 14.1C18 9.2 12 2.5 12 2.5Z"
        stroke="white"
        strokeWidth="2"
        strokeLinecap="round"
        strokeLinejoin="round"
      />
      <path
        d="M9.5 14.2L11.2 15.9L14.8 12.1"
        stroke="#7B90C2"
        strokeWidth="2.1"
        strokeLinecap="round"
        strokeLinejoin="round"
      />
    </svg>
  </div>
);

export const AvatarCircle: React.FC<{ label: string; size?: number; online?: boolean }> = ({
  label,
  size = 42,
  online,
}) => {
  const initials = label
    .replace(/^@/, '')
    .split(/[\s._-]+/)
    .filter(Boolean)
    .slice(0, 2)
    .map((p) => p[0].toUpperCase())
    .join('') || 'TD';

  return (
    <div style={{ position: 'relative', width: size, height: size, flexShrink: 0 }}>
      <div
        style={{
          width: size,
          height: size,
          borderRadius: '999px',
          background: 'var(--td-avatar-bg)',
          color: 'var(--td-avatar-fg)',
          display: 'grid',
          placeItems: 'center',
          fontWeight: 700,
          fontSize: Math.max(12, Math.round(size * 0.36)),
          border: '1px solid var(--td-border)',
        }}
      >
        {initials}
      </div>
      {online !== undefined && (
        <span
          style={{
            position: 'absolute',
            right: 0,
            bottom: 0,
            width: Math.max(10, Math.round(size * 0.26)),
            height: Math.max(10, Math.round(size * 0.26)),
            borderRadius: '999px',
            background: online ? 'var(--td-online)' : 'var(--td-offline)',
            border: '2px solid var(--td-surface)',
          }}
        />
      )}
    </div>
  );
};

export const DeviceTypeIcon: React.FC<{ type: DeviceType; size?: number }> = ({ type, size = 18 }) => {
  if (type === 'ANDROID_TV') return <Tv size={size} />;
  if (type === 'DESKTOP') return <Monitor size={size} />;
  if (type === 'WEB') return <Globe size={size} />;
  return <Smartphone size={size} />;
};

export const WebPlatformBadge: React.FC = () => (
  <span
    style={{
      display: 'inline-flex',
      alignItems: 'center',
      gap: 5,
      fontSize: 11,
      fontWeight: 600,
      padding: '3px 9px',
      borderRadius: 999,
      background: 'var(--td-pill-bg)',
      border: '1px solid var(--td-border)',
      color: 'var(--td-accent-soft)',
    }}
  >
    <Globe size={12} />
    Web
  </span>
);

export const StatusBadge: React.FC<{ label: string; tone?: 'online' | 'accent' | 'warn' | 'error' | 'muted' }> = ({
  label,
  tone = 'muted',
}) => {
  const colors = {
    online: { bg: 'rgba(34, 197, 94, 0.14)', fg: '#22C55E' },
    accent: { bg: 'rgba(123, 144, 194, 0.16)', fg: '#7B90C2' },
    warn: { bg: 'rgba(245, 158, 11, 0.16)', fg: '#F59E0B' },
    error: { bg: 'rgba(239, 68, 68, 0.15)', fg: '#EF4444' },
    muted: { bg: 'var(--td-pill-bg)', fg: 'var(--td-text-muted)' },
  }[tone];

  return (
    <span
      style={{
        display: 'inline-flex',
        alignItems: 'center',
        padding: '3px 10px',
        borderRadius: 999,
        fontSize: 11,
        fontWeight: 700,
        background: colors.bg,
        color: colors.fg,
        whiteSpace: 'nowrap',
      }}
    >
      {label}
    </span>
  );
};

export const ToggleSwitch: React.FC<{ checked: boolean; onChange: (v: boolean) => void }> = ({ checked, onChange }) => (
  <button
    type="button"
    role="switch"
    aria-checked={checked}
    onClick={(e) => {
      e.stopPropagation();
      onChange(!checked);
    }}
    style={{
      width: 48,
      height: 28,
      borderRadius: 999,
      border: '1px solid var(--td-border)',
      background: checked ? 'var(--td-accent)' : 'var(--td-surface-high)',
      position: 'relative',
      cursor: 'pointer',
      transition: 'background 0.18s ease',
      flexShrink: 0,
    }}
  >
    <span
      style={{
        position: 'absolute',
        top: 3,
        left: checked ? 23 : 3,
        width: 20,
        height: 20,
        borderRadius: '999px',
        background: '#FFFFFF',
        transition: 'left 0.18s ease',
        boxShadow: '0 2px 6px rgba(0,0,0,0.3)',
      }}
    />
  </button>
);

export const PillSegmentedControl: React.FC<{
  options: string[];
  selectedIndex: number;
  onSelect: (index: number) => void;
}> = ({ options, selectedIndex, onSelect }) => (
  <div
    style={{
      display: 'grid',
      gridTemplateColumns: `repeat(${options.length}, minmax(0, 1fr))`,
      gap: 4,
      padding: 4,
      borderRadius: 999,
      background: 'var(--td-pill-bg)',
      border: '1px solid var(--td-border)',
    }}
  >
    {options.map((label, i) => {
      const active = i === selectedIndex;
      return (
        <button
          key={label}
          type="button"
          onClick={() => onSelect(i)}
          style={{
            border: 'none',
            borderRadius: 999,
            padding: '8px 12px',
            fontSize: 13,
            fontWeight: 600,
            cursor: 'pointer',
            background: active ? 'var(--td-accent)' : 'transparent',
            color: active ? '#FFFFFF' : 'var(--td-text-muted)',
            transition: 'all 0.16s ease',
          }}
        >
          {label}
        </button>
      );
    })}
  </div>
);

export const GlassCard: React.FC<{
  children: React.ReactNode;
  style?: React.CSSProperties;
  className?: string;
}> = ({ children, style, className = '' }) => (
  <div className={`td-glass-card ${className}`} style={{ padding: 18, ...style }}>
    {children}
  </div>
);

export const SkeletonCard: React.FC<{ rows?: number }> = ({ rows = 3 }) => (
  <GlassCard style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
    {Array.from({ length: rows }).map((_, i) => (
      <div key={i} className="td-skeleton" style={{ height: 48, width: '100%' }} />
    ))}
  </GlassCard>
);
