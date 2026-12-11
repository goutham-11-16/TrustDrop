import React, { useState } from 'react';
import { Plus, Send, Trash2, Users, X } from 'lucide-react';
import { useTrustDrop } from '../state/TrustDropContext';
import { AvatarCircle, GlassCard, StatusBadge } from '../components/CommonUi';
import { TrustGroup } from '../types/trustdrop';

export const GroupsScreen: React.FC = () => {
  const {
    groups,
    contacts,
    createGroup,
    addGroupMember,
    removeGroupMember,
    sendFilesToGroup,
    showToast,
  } = useTrustDrop();

  const [showCreate, setShowCreate] = useState(false);
  const [groupName, setGroupName] = useState('');
  const [groupDesc, setGroupDesc] = useState('');
  const [selectedIds, setSelectedIds] = useState<string[]>([]);
  const [activeGroup, setActiveGroup] = useState<TrustGroup | null>(null);

  const accepted = contacts.filter((c) => c.status === 'ACCEPTED');

  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 16 }}>
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
        <div>
          <h1 style={{ margin: 0, fontSize: 24, fontWeight: 800 }}>Groups</h1>
          <div style={{ fontSize: 13, color: 'var(--td-text-muted)' }}>
            Share across multiple trusted contacts (per-contact permissions enforced)
          </div>
        </div>
        <button type="button" className="td-btn-primary" onClick={() => setShowCreate(true)}>
          <Plus size={16} /> New Group
        </button>
      </div>

      {groups.length === 0 ? (
        <GlassCard style={{ textAlign: 'center', padding: 28, color: 'var(--td-text-muted)' }}>
          <Users size={28} style={{ marginBottom: 8 }} />
          <div>No groups yet. Create one to share files with several trusted contacts at once.</div>
        </GlassCard>
      ) : (
        <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          {groups.map((g) => (
            <GlassCard key={g.groupId} style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
              <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 10 }}>
                <div>
                  <div style={{ fontWeight: 800, fontSize: 17 }}>{g.name}</div>
                  <div style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>
                    {g.members.length} members · {g.members.filter((m) => m.isOnline).length} online
                    {g.description ? ` · ${g.description}` : ''}
                  </div>
                </div>
                <div style={{ display: 'flex', gap: 8 }}>
                  <label className="td-btn-primary" style={{ padding: '8px 14px', fontSize: 12, cursor: 'pointer' }}>
                    <Send size={13} /> Send to Group
                    <input
                      type="file"
                      multiple
                      hidden
                      onChange={(e) => {
                        const files = Array.from(e.target.files || []);
                        if (files.length) sendFilesToGroup(g, files);
                      }}
                    />
                  </label>
                  <button type="button" className="td-btn-secondary" style={{ padding: '8px 12px', fontSize: 12 }} onClick={() => setActiveGroup(g)}>
                    Members
                  </button>
                </div>
              </div>
              <div style={{ display: 'flex', flexWrap: 'wrap', gap: 8 }}>
                {g.members.map((m) => (
                  <div key={m.userId} style={{ display: 'inline-flex', alignItems: 'center', gap: 6, padding: '4px 10px', borderRadius: 999, background: 'var(--td-pill-bg)', fontSize: 12 }}>
                    <AvatarCircle label={m.name} size={22} online={m.isOnline} />
                    <span>{m.name}</span>
                  </div>
                ))}
              </div>
            </GlassCard>
          ))}
        </div>
      )}

      {showCreate && (
        <div style={{ position: 'fixed', inset: 0, zIndex: 92, background: 'rgba(0,0,0,0.72)', backdropFilter: 'blur(12px)', display: 'grid', placeItems: 'center', padding: 18 }}>
          <div className="td-glass-card" style={{ width: '100%', maxWidth: 420, padding: 22, display: 'flex', flexDirection: 'column', gap: 12 }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <div style={{ fontWeight: 800, fontSize: 17 }}>Create Group</div>
              <button type="button" className="td-btn-secondary" style={{ padding: 7 }} onClick={() => setShowCreate(false)}>
                <X size={16} />
              </button>
            </div>
            <input className="td-input" placeholder="Group name" value={groupName} onChange={(e) => setGroupName(e.target.value)} />
            <input className="td-input" placeholder="Description (optional)" value={groupDesc} onChange={(e) => setGroupDesc(e.target.value)} />
            <div style={{ fontSize: 12, fontWeight: 700, color: 'var(--td-text-muted)' }}>Select Contacts</div>
            <div style={{ maxHeight: 180, overflowY: 'auto', display: 'flex', flexDirection: 'column', gap: 6 }}>
              {accepted.map((c) => {
                const picked = selectedIds.includes(c.userId);
                return (
                  <button
                    key={c.userId}
                    type="button"
                    className="td-btn-secondary"
                    style={{
                      justifyContent: 'space-between',
                      borderColor: picked ? 'var(--td-accent-soft)' : 'var(--td-border)',
                      background: picked ? 'rgba(72,89,130,0.25)' : 'var(--td-pill-bg)',
                    }}
                    onClick={() =>
                      setSelectedIds((prev) =>
                        picked ? prev.filter((id) => id !== c.userId) : [...prev, c.userId],
                      )
                    }
                  >
                    <span>{c.nickname || c.displayName} ({c.username})</span>
                    {picked && <StatusBadge label="Selected" tone="accent" />}
                  </button>
                );
              })}
            </div>
            <button
              type="button"
              className="td-btn-primary"
              disabled={!groupName.trim()}
              onClick={async () => {
                try {
                  await createGroup(groupName.trim(), groupDesc.trim(), selectedIds);
                  setGroupName('');
                  setGroupDesc('');
                  setSelectedIds([]);
                  setShowCreate(false);
                } catch (e) {
                  showToast((e as Error).message);
                }
              }}
            >
              Create Group
            </button>
          </div>
        </div>
      )}

      {activeGroup && (
        <div style={{ position: 'fixed', inset: 0, zIndex: 92, background: 'rgba(0,0,0,0.72)', backdropFilter: 'blur(12px)', display: 'grid', placeItems: 'center', padding: 18 }}>
          <div className="td-glass-card" style={{ width: '100%', maxWidth: 420, padding: 22, display: 'flex', flexDirection: 'column', gap: 12 }}>
            <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
              <div style={{ fontWeight: 800, fontSize: 17 }}>{activeGroup.name} Members</div>
              <button type="button" className="td-btn-secondary" style={{ padding: 7 }} onClick={() => setActiveGroup(null)}>
                <X size={16} />
              </button>
            </div>
            {activeGroup.members.map((m) => (
              <div key={m.userId} style={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}>
                <div>
                  <div style={{ fontWeight: 600, fontSize: 14 }}>{m.name}</div>
                  <div style={{ fontSize: 12, color: 'var(--td-text-muted)' }}>{m.username} · {m.role}</div>
                </div>
                {m.role !== 'OWNER' && (
                  <button
                    type="button"
                    className="td-btn-danger"
                    style={{ padding: 6 }}
                    onClick={async () => {
                      await removeGroupMember(activeGroup.groupId, m.userId);
                      setActiveGroup(null);
                    }}
                  >
                    <Trash2 size={14} />
                  </button>
                )}
              </div>
            ))}
            {accepted.filter((c) => !activeGroup.members.some((m) => m.userId === c.userId)).length > 0 && (
              <>
                <div style={{ fontSize: 12, fontWeight: 700, color: 'var(--td-text-muted)', marginTop: 6 }}>Add Contact</div>
                {accepted
                  .filter((c) => !activeGroup.members.some((m) => m.userId === c.userId))
                  .map((c) => (
                    <button
                      key={c.userId}
                      type="button"
                      className="td-btn-secondary"
                      onClick={async () => {
                        await addGroupMember(activeGroup.groupId, c.userId);
                        setActiveGroup(null);
                      }}
                    >
                      + {c.nickname || c.displayName}
                    </button>
                  ))}
              </>
            )}
          </div>
        </div>
      )}
    </div>
  );
};
