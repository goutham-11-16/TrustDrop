import express from 'express';
import { z } from 'zod';
import { newId } from '../security/crypto.js';

const createGroupSchema = z.object({
  name: z.string().min(1).max(60),
  description: z.string().max(160).default(''),
  memberUserIds: z.array(z.string()).default([]),
});

const patchGroupSchema = z.object({
  name: z.string().min(1).max(60).optional(),
  description: z.string().max(160).optional(),
});

const addMemberSchema = z.object({
  userId: z.string().min(4),
  role: z.enum(['ADMIN', 'MEMBER']).default('MEMBER'),
});

const updateRoleSchema = z.object({
  role: z.enum(['OWNER', 'ADMIN', 'MEMBER']),
});

async function isMutuallyTrusted(db, userA, userB) {
  const forward = await db.get(
    `SELECT status, transfer_permission FROM contacts
     WHERE owner_user_id = $1 AND contact_user_id = $2`,
    [userA, userB],
  );
  const reverse = await db.get(
    `SELECT status, transfer_permission FROM contacts
     WHERE owner_user_id = $1 AND contact_user_id = $2`,
    [userB, userA],
  );
  return Boolean(
    forward?.status === 'ACCEPTED' &&
      forward.transfer_permission !== 'BLOCK' &&
      reverse?.status === 'ACCEPTED' &&
      reverse.transfer_permission !== 'BLOCK',
  );
}

async function hydrateGroup(db, hub, groupRow, viewerUserId) {
  const memberRows = await db.all(
    `SELECT gm.user_id, gm.role, gm.joined_at, u.username, u.display_name
     FROM group_members gm
     JOIN users u ON u.user_id = gm.user_id
     WHERE gm.group_id = $1
     ORDER BY gm.joined_at ASC`,
    [groupRow.group_id],
  );

  const devicesByUser = new Map();
  const visibleMembers = new Set([viewerUserId]);

  if (memberRows.length > 0) {
    const otherIds = memberRows.map((m) => m.user_id).filter((id) => id !== viewerUserId);
    if (otherIds.length > 0) {
      const placeholders = otherIds.map((_, i) => `$${i + 2}`).join(', ');
      const relRows = await db.all(
        `SELECT owner_user_id, contact_user_id, status, transfer_permission
         FROM contacts
         WHERE (owner_user_id = $1 AND contact_user_id IN (${placeholders}))
            OR (contact_user_id = $1 AND owner_user_id IN (${placeholders}))`,
        [viewerUserId, ...otherIds],
      );
      const viewerToPeer = new Map();
      const peerToViewer = new Map();
      for (const r of relRows) {
        if (r.owner_user_id === viewerUserId) viewerToPeer.set(r.contact_user_id, r);
        else peerToViewer.set(r.owner_user_id, r);
      }
      for (const peerId of otherIds) {
        const fwd = viewerToPeer.get(peerId);
        const rev = peerToViewer.get(peerId);
        if (
          fwd?.status === 'ACCEPTED' &&
          fwd.transfer_permission !== 'BLOCK' &&
          rev?.status === 'ACCEPTED' &&
          rev.transfer_permission !== 'BLOCK'
        ) {
          visibleMembers.add(peerId);
        }
      }
    }

    const idsToQuery = [...visibleMembers];
    const placeholders = idsToQuery.map((_, i) => `$${i + 1}`).join(', ');
    const devRows = await db.all(
      `SELECT device_id, user_id FROM devices
       WHERE user_id IN (${placeholders}) AND revoked_at IS NULL`,
      idsToQuery,
    );
    for (const d of devRows) {
      if (!devicesByUser.has(d.user_id)) devicesByUser.set(d.user_id, []);
      devicesByUser.get(d.user_id).push(d.device_id);
    }
  }

  const members = memberRows.map((m) => {
    const visible = visibleMembers.has(m.user_id);
    const devIds = visible ? (devicesByUser.get(m.user_id) || []) : [];
    return {
      userId: m.user_id,
      name: m.display_name,
      username: m.username,
      role: m.role,
      isOnline: visible ? devIds.some((id) => hub.isDeviceOnline(id)) : false,
      deviceCount: visible ? devIds.length : 0,
    };
  });

  return {
    groupId: groupRow.group_id,
    name: groupRow.group_name,
    description: groupRow.description,
    createdAt: groupRow.created_at,
    members,
  };
}

export function createGroupsRouter({ db, requireAuth, hub }) {
  const router = express.Router();

  router.get('/groups', requireAuth, async (req, res, next) => {
    try {
      const groupRows = await db.all(
        `SELECT g.group_id, g.owner_user_id, g.group_name, g.description, g.created_at
         FROM groups g
         JOIN group_members gm ON gm.group_id = g.group_id
         WHERE gm.user_id = $1
         ORDER BY g.created_at DESC`,
        [req.auth.userId],
      );
      const groups = [];
      for (const g of groupRows) {
        groups.push(await hydrateGroup(db, hub, g, req.auth.userId));
      }
      return res.json({ groups });
    } catch (err) {
      next(err);
    }
  });

  router.post('/groups', requireAuth, async (req, res, next) => {
    try {
      const parsed = createGroupSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid group payload', details: parsed.error.flatten() });
      }
      const uniquePeerIds = [...new Set(parsed.data.memberUserIds)].filter((id) => id !== req.auth.userId);
      const acceptedPeers = [];

      for (const peerId of uniquePeerIds) {
        const trusted = await isMutuallyTrusted(db, req.auth.userId, peerId);
        if (!trusted) {
          return res.status(403).json({ error: `User ${peerId} must be a mutually accepted, unblocked contact` });
        }
        acceptedPeers.push(peerId);
      }

      const now = new Date().toISOString();
      const groupId = newId('grp');

      await db.transaction(async (tx) => {
        await tx.run(
          `INSERT INTO groups (group_id, owner_user_id, group_name, description, created_at, updated_at)
           VALUES ($1, $2, $3, $4, $5, $6)`,
          [groupId, req.auth.userId, parsed.data.name.trim(), parsed.data.description.trim(), now, now],
        );
        await tx.run(
          `INSERT INTO group_members (group_id, user_id, role, joined_at)
           VALUES ($1, $2, 'OWNER', $3)`,
          [groupId, req.auth.userId, now],
        );
        for (const peerId of acceptedPeers) {
          await tx.run(
            `INSERT INTO group_members (group_id, user_id, role, joined_at)
             VALUES ($1, $2, 'MEMBER', $3)`,
            [groupId, peerId, now],
          );
          await tx.run(
            `INSERT INTO notifications (notification_id, user_id, kind, title, body, unread, created_at)
             VALUES ($1, $2, $3, $4, $5, $6, $7)`,
            [
              newId('notif'),
              peerId,
              'GROUP_INVITE',
              'Added to group',
              `${req.auth.user.displayName} added you to ${parsed.data.name.trim()}.`,
              1,
              now,
            ],
          );
        }
      });

      const createdRow = await db.get('SELECT * FROM groups WHERE group_id = $1', [groupId]);
      return res.status(201).json({ group: await hydrateGroup(db, hub, createdRow, req.auth.userId) });
    } catch (err) {
      next(err);
    }
  });

  router.patch('/groups/:groupId', requireAuth, async (req, res, next) => {
    try {
      const parsed = patchGroupSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid group update' });
      }
      const actor = await db.get(
        'SELECT role FROM group_members WHERE group_id = $1 AND user_id = $2',
        [req.params.groupId, req.auth.userId],
      );
      if (!actor || !['OWNER', 'ADMIN'].includes(actor.role)) {
        return res.status(403).json({ error: 'Only group owners or admins can edit group details' });
      }
      const existing = await db.get('SELECT * FROM groups WHERE group_id = $1', [req.params.groupId]);
      if (!existing) {
        return res.status(404).json({ error: 'Group not found' });
      }

      const nextName = parsed.data.name?.trim() || existing.group_name;
      const nextDesc = parsed.data.description !== undefined ? parsed.data.description.trim() : existing.description;
      const now = new Date().toISOString();
      await db.run(
        'UPDATE groups SET group_name = $1, description = $2, updated_at = $3 WHERE group_id = $4',
        [nextName, nextDesc, now, existing.group_id],
      );
      const updated = await db.get('SELECT * FROM groups WHERE group_id = $1', [existing.group_id]);
      return res.json({ group: await hydrateGroup(db, hub, updated, req.auth.userId) });
    } catch (err) {
      next(err);
    }
  });

  router.post('/groups/:groupId/members', requireAuth, async (req, res, next) => {
    try {
      const parsed = addMemberSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid member payload' });
      }
      const actor = await db.get(
        'SELECT role FROM group_members WHERE group_id = $1 AND user_id = $2',
        [req.params.groupId, req.auth.userId],
      );
      if (!actor || !['OWNER', 'ADMIN'].includes(actor.role)) {
        return res.status(403).json({ error: 'Only group owners or admins can add members' });
      }
      const trusted = await isMutuallyTrusted(db, req.auth.userId, parsed.data.userId);
      if (!trusted) {
        return res.status(403).json({ error: 'Can only add mutually accepted, unblocked trusted contacts to a group' });
      }

      const existingMember = await db.get(
        'SELECT user_id FROM group_members WHERE group_id = $1 AND user_id = $2',
        [req.params.groupId, parsed.data.userId],
      );
      if (existingMember) {
        return res.status(409).json({ error: 'User is already in the group' });
      }

      const now = new Date().toISOString();
      await db.run(
        'INSERT INTO group_members (group_id, user_id, role, joined_at) VALUES ($1, $2, $3, $4)',
        [req.params.groupId, parsed.data.userId, parsed.data.role, now],
      );
      const updated = await db.get('SELECT * FROM groups WHERE group_id = $1', [req.params.groupId]);
      return res.status(201).json({ group: await hydrateGroup(db, hub, updated, req.auth.userId) });
    } catch (err) {
      next(err);
    }
  });

  router.patch('/groups/:groupId/members/:userId', requireAuth, async (req, res, next) => {
    try {
      const parsed = updateRoleSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid role payload' });
      }
      const actor = await db.get(
        'SELECT role FROM group_members WHERE group_id = $1 AND user_id = $2',
        [req.params.groupId, req.auth.userId],
      );
      if (!actor || actor.role !== 'OWNER') {
        return res.status(403).json({ error: 'Only the group owner can change member roles' });
      }
      if (req.params.userId === req.auth.userId && parsed.data.role !== 'OWNER') {
        const owners = await db.all(
          `SELECT user_id FROM group_members WHERE group_id = $1 AND role = 'OWNER'`,
          [req.params.groupId],
        );
        if (owners.length <= 1) {
          return res.status(400).json({ error: 'Cannot demote the sole owner of the group' });
        }
      }
      const resUpdate = await db.run(
        'UPDATE group_members SET role = $1 WHERE group_id = $2 AND user_id = $3',
        [parsed.data.role, req.params.groupId, req.params.userId],
      );
      if (resUpdate.changes === 0) {
        return res.status(404).json({ error: 'Group member not found' });
      }
      return res.json({ updated: true, userId: req.params.userId, role: parsed.data.role });
    } catch (err) {
      next(err);
    }
  });

  router.delete('/groups/:groupId/members/:userId', requireAuth, async (req, res, next) => {
    try {
      const isSelf = req.params.userId === req.auth.userId;
      const actor = await db.get(
        'SELECT role FROM group_members WHERE group_id = $1 AND user_id = $2',
        [req.params.groupId, req.auth.userId],
      );
      if (!actor) {
        return res.status(404).json({ error: 'Group not found' });
      }
      if (!isSelf && !['OWNER', 'ADMIN'].includes(actor.role)) {
        return res.status(403).json({ error: 'Insufficient permission to remove member' });
      }
      const del = await db.run(
        'DELETE FROM group_members WHERE group_id = $1 AND user_id = $2',
        [req.params.groupId, req.params.userId],
      );
      if (del.changes === 0) {
        return res.status(404).json({ error: 'Group member not found' });
      }
      return res.json({ removed: true, userId: req.params.userId });
    } catch (err) {
      next(err);
    }
  });

  return router;
}
