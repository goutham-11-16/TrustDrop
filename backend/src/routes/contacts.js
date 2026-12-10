import express from 'express';
import { z } from 'zod';
import { newId, normalizeUsername } from '../security/crypto.js';

const requestSchema = z.object({
  query: z.string().min(2).max(160),
});

const patchContactSchema = z.object({
  nickname: z.string().max(60).nullable().optional(),
  isFavourite: z.boolean().optional(),
  transferPermission: z.enum(['ALWAYS_ACCEPT', 'ASK_EVERY_TIME', 'BLOCK']).optional(),
});

function extractLookupTarget(raw) {
  const trimmed = String(raw || '').trim();
  if (trimmed.toLowerCase().startsWith('trustdrop://connect/')) {
    const queryPart = trimmed.includes('?') ? trimmed.split('?')[1] : '';
    const params = new URLSearchParams(queryPart);
    const u = params.get('u');
    if (u) return u.trim();
    return trimmed.slice('trustdrop://connect/'.length).split('?')[0].trim();
  }
  return trimmed;
}

async function resolveUser(db, rawInput) {
  const q = extractLookupTarget(rawInput);
  if (!q) return null;
  if (q.startsWith('td_usr_')) {
    return db.get(
      'SELECT user_id, username, display_name, invite_code FROM users WHERE user_id = $1',
      [q],
    );
  }
  if (/^TD-[A-Z0-9]{4,}(?:-[A-Z0-9]{3,})+$/i.test(q)) {
    return db.get(
      'SELECT user_id, username, display_name, invite_code FROM users WHERE UPPER(invite_code) = $1',
      [q.toUpperCase()],
    );
  }
  const normalized = normalizeUsername(q);
  return db.get(
    'SELECT user_id, username, display_name, invite_code FROM users WHERE username_lower = $1',
    [normalized],
  );
}

async function removeUnblockedMutualRows(tx, actorUserId, peerUserId) {
  await tx.run(
    'DELETE FROM contacts WHERE owner_user_id = $1 AND contact_user_id = $2',
    [actorUserId, peerUserId],
  );
  // Never let a blocked user erase the blocker's BLOCKED record
  await tx.run(
    `DELETE FROM contacts
     WHERE owner_user_id = $1 AND contact_user_id = $2
       AND status != 'BLOCKED' AND transfer_permission != 'BLOCK'`,
    [peerUserId, actorUserId],
  );
}

export function createContactsRouter({ config, db, requireAuth, hub }) {
  const router = express.Router();

  router.get('/users/lookup', requireAuth, async (req, res, next) => {
    try {
      const target = await resolveUser(db, req.query.q || '');
      if (!target) {
        return res.status(404).json({ error: 'User not found' });
      }
      return res.json({
        user: {
          userId: target.user_id,
          username: target.username,
          displayName: target.display_name,
        },
      });
    } catch (err) {
      next(err);
    }
  });

  router.get('/contacts', requireAuth, async (req, res, next) => {
    try {
      let limit = 100;
      let offset = 0;
      if (req.query.limit !== undefined) {
        if (!/^\d+$/.test(String(req.query.limit).trim())) {
          return res.status(400).json({ error: 'Invalid limit parameter: must be a positive integer (1-200)' });
        }
        limit = Number(req.query.limit);
        if (limit < 1 || limit > 200) {
          return res.status(400).json({ error: 'Invalid limit parameter: must be between 1 and 200' });
        }
      }
      if (req.query.offset !== undefined) {
        if (!/^\d+$/.test(String(req.query.offset).trim())) {
          return res.status(400).json({ error: 'Invalid offset parameter: must be >= 0' });
        }
        offset = Number(req.query.offset);
      }

      const now = new Date().toISOString();
      // Auto-purge expired pending requests involving this user
      await db.run(
        `DELETE FROM contacts
         WHERE (owner_user_id = $1 OR contact_user_id = $2)
           AND status IN ('PENDING_INCOMING', 'PENDING_OUTGOING')
           AND expires_at IS NOT NULL AND expires_at < $3`,
        [req.auth.userId, req.auth.userId, now],
      );

      const rows = await db.all(
        `SELECT c.contact_id, c.contact_user_id, c.nickname, c.is_favourite, c.status, c.transfer_permission, c.expires_at,
                u.username, u.display_name,
                peer.status AS peer_status, peer.transfer_permission AS peer_permission
         FROM contacts c
         JOIN users u ON u.user_id = c.contact_user_id
         LEFT JOIN contacts peer
           ON peer.owner_user_id = c.contact_user_id AND peer.contact_user_id = c.owner_user_id
         WHERE c.owner_user_id = $1
         ORDER BY c.is_favourite DESC, c.created_at DESC
         LIMIT $2 OFFSET $3`,
        [req.auth.userId, limit, offset],
      );

      let total = offset + rows.length;
      if (offset > 0 || rows.length === limit) {
        const countRow = await db.get(
          'SELECT COUNT(*) AS cnt FROM contacts WHERE owner_user_id = $1',
          [req.auth.userId],
        );
        total = Number(countRow?.cnt ?? total);
      }

      // Only expose devices & live online presence when mutual trust exists and neither side blocked
      const visiblePeerIds = rows
        .filter(
          (c) =>
            c.status === 'ACCEPTED' &&
            c.transfer_permission !== 'BLOCK' &&
            c.peer_status === 'ACCEPTED' &&
            c.peer_permission !== 'BLOCK',
        )
        .map((c) => c.contact_user_id);

      const devicesByUser = new Map();
      if (visiblePeerIds.length > 0) {
        const placeholders = visiblePeerIds.map((_, i) => `$${i + 1}`).join(', ');
        const devRows = await db.all(
          `SELECT device_id, user_id, device_name, device_type, public_key_fingerprint, last_seen, created_at
           FROM devices
           WHERE user_id IN (${placeholders}) AND revoked_at IS NULL
           ORDER BY created_at ASC`,
          visiblePeerIds,
        );
        for (const d of devRows) {
          if (!devicesByUser.has(d.user_id)) devicesByUser.set(d.user_id, []);
          devicesByUser.get(d.user_id).push({
            deviceId: d.device_id,
            name: d.device_name,
            type: d.device_type,
            isOnline: hub.isDeviceOnline(d.device_id),
            lastSeen: hub.isDeviceOnline(d.device_id) ? 'Online' : d.last_seen,
            registeredAt: d.created_at,
            publicKeyFingerprint: d.public_key_fingerprint,
            isRevoked: false,
          });
        }
      }

      const contacts = rows.map((c) => {
        const mutuallyVisible =
          c.status === 'ACCEPTED' &&
          c.transfer_permission !== 'BLOCK' &&
          c.peer_status === 'ACCEPTED' &&
          c.peer_permission !== 'BLOCK';
        return {
          contactId: c.contact_id,
          userId: c.contact_user_id,
          username: c.username,
          displayName: c.display_name,
          nickname: c.nickname,
          isFavourite: Boolean(c.is_favourite),
          status: c.status,
          permission: c.transfer_permission,
          expiresAt: c.expires_at || null,
          devices: mutuallyVisible ? (devicesByUser.get(c.contact_user_id) || []) : [],
        };
      });

      return res.json({
        contacts,
        total,
        limit,
        offset,
        hasMore: offset + contacts.length < total,
      });
    } catch (err) {
      next(err);
    }
  });

  router.post('/contacts/request', requireAuth, async (req, res, next) => {
    try {
      const parsed = requestSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid contact request payload' });
      }
      const target = await resolveUser(db, parsed.data.query);
      if (!target) {
        return res.status(404).json({ error: 'No TrustDrop user matches that username, ID, or code' });
      }
      if (target.user_id === req.auth.userId) {
        return res.status(400).json({ error: 'You cannot add yourself as a contact' });
      }

      const existingMine = await db.get(
        'SELECT contact_id, status, expires_at FROM contacts WHERE owner_user_id = $1 AND contact_user_id = $2',
        [req.auth.userId, target.user_id],
      );
      const existingTheirs = await db.get(
        'SELECT contact_id, status FROM contacts WHERE owner_user_id = $1 AND contact_user_id = $2',
        [target.user_id, req.auth.userId],
      );

      if (existingTheirs?.status === 'BLOCKED') {
        return res.status(403).json({ error: 'You are blocked by this user' });
      }
      if (existingMine?.status === 'ACCEPTED') {
        return res.status(409).json({ error: `${target.username} is already a trusted contact` });
      }
      const nowMs = Date.now();
      const now = new Date(nowMs).toISOString();
      const expiresAt = new Date(nowMs + config.contactRequestTtlSeconds * 1000).toISOString();

      if (existingMine?.status === 'PENDING_OUTGOING' && (!existingMine.expires_at || new Date(existingMine.expires_at).getTime() >= nowMs)) {
        return res.status(409).json({ error: `Request to ${target.username} is already pending` });
      }

      const myContactId = existingMine?.contact_id || newId('cnt');
      const peerContactId = existingTheirs?.contact_id || newId('cnt');
      const notifId = newId('notif');

      await db.transaction(async (tx) => {
        if (existingMine) {
          await tx.run(
            'UPDATE contacts SET status = $1, pre_block_status = NULL, was_accepted = 0, expires_at = $2, updated_at = $3 WHERE contact_id = $4',
            ['PENDING_OUTGOING', expiresAt, now, myContactId],
          );
        } else {
          await tx.run(
            `INSERT INTO contacts (contact_id, owner_user_id, contact_user_id, status, pre_block_status, was_accepted, transfer_permission, expires_at, created_at, updated_at)
             VALUES ($1, $2, $3, $4, NULL, 0, $5, $6, $7, $8)`,
            [myContactId, req.auth.userId, target.user_id, 'PENDING_OUTGOING', 'ASK_EVERY_TIME', expiresAt, now, now],
          );
        }

        if (existingTheirs) {
          await tx.run(
            'UPDATE contacts SET status = $1, pre_block_status = NULL, was_accepted = 0, expires_at = $2, updated_at = $3 WHERE contact_id = $4',
            ['PENDING_INCOMING', expiresAt, now, peerContactId],
          );
        } else {
          await tx.run(
            `INSERT INTO contacts (contact_id, owner_user_id, contact_user_id, status, pre_block_status, was_accepted, transfer_permission, expires_at, created_at, updated_at)
             VALUES ($1, $2, $3, $4, NULL, 0, $5, $6, $7, $8)`,
            [peerContactId, target.user_id, req.auth.userId, 'PENDING_INCOMING', 'ASK_EVERY_TIME', expiresAt, now, now],
          );
        }

        await tx.run(
          `INSERT INTO notifications (notification_id, user_id, kind, title, body, related_contact_id, unread, created_at)
           VALUES ($1, $2, $3, $4, $5, $6, $7, $8)`,
          [
            notifId,
            target.user_id,
            'FRIEND_REQUEST',
            'New trust request',
            `${req.auth.user.displayName} (${req.auth.user.username}) wants to connect.`,
            peerContactId,
            1,
            now,
          ],
        );
      });

      hub.broadcastUserEvent(target.user_id, {
        type: 'contact:request',
        contactId: peerContactId,
        fromUser: {
          userId: req.auth.userId,
          username: req.auth.user.username,
          displayName: req.auth.user.displayName,
        },
      });

      return res.status(201).json({
        contact: {
          contactId: myContactId,
          userId: target.user_id,
          username: target.username,
          displayName: target.display_name,
          nickname: null,
          isFavourite: false,
          status: 'PENDING_OUTGOING',
          permission: 'ASK_EVERY_TIME',
          devices: [],
        },
      });
    } catch (err) {
      next(err);
    }
  });

  router.post('/contacts/:contactId/accept', requireAuth, async (req, res, next) => {
    try {
      const row = await db.get(
        `SELECT contact_id, owner_user_id, contact_user_id, status, expires_at
         FROM contacts WHERE contact_id = $1 AND owner_user_id = $2`,
        [req.params.contactId, req.auth.userId],
      );
      if (!row) {
        return res.status(404).json({ error: 'Contact request not found' });
      }
      if (row.status !== 'PENDING_INCOMING') {
        return res.status(400).json({ error: 'Only incoming pending requests can be accepted' });
      }
      if (row.expires_at && new Date(row.expires_at).getTime() < Date.now()) {
        await db.transaction(async (tx) => {
          await removeUnblockedMutualRows(tx, req.auth.userId, row.contact_user_id);
        });
        return res.status(410).json({ error: 'Contact request expired' });
      }

      const now = new Date().toISOString();
      let peerBlocked = false;
      await db.transaction(async (tx) => {
        const peerRow = await tx.get(
          'SELECT status FROM contacts WHERE owner_user_id = $1 AND contact_user_id = $2',
          [row.contact_user_id, req.auth.userId],
        );
        peerBlocked = peerRow?.status === 'BLOCKED';

        await tx.run(
          'UPDATE contacts SET status = $1, was_accepted = 1, pre_block_status = NULL, expires_at = NULL, updated_at = $2 WHERE owner_user_id = $3 AND contact_user_id = $4',
          ['ACCEPTED', now, req.auth.userId, row.contact_user_id],
        );
        // Never overwrite a peer's explicit BLOCKED status when accepting an older request
        await tx.run(
          `UPDATE contacts
           SET status = CASE WHEN status = 'BLOCKED' THEN 'BLOCKED' ELSE 'ACCEPTED' END,
               pre_block_status = CASE WHEN status = 'BLOCKED' THEN 'ACCEPTED' ELSE NULL END,
               was_accepted = 1,
               expires_at = NULL,
               updated_at = $1
           WHERE owner_user_id = $2 AND contact_user_id = $3`,
          [now, row.contact_user_id, req.auth.userId],
        );
        await tx.run(
          'UPDATE notifications SET unread = 0 WHERE user_id = $1 AND related_contact_id = $2',
          [req.auth.userId, row.contact_id],
        );
        if (!peerBlocked) {
          await tx.run(
            `INSERT INTO notifications (notification_id, user_id, kind, title, body, unread, created_at)
             VALUES ($1, $2, $3, $4, $5, $6, $7)`,
            [
              newId('notif'),
              row.contact_user_id,
              'FRIEND_REQUEST',
              'Trust request accepted',
              `${req.auth.user.displayName} (${req.auth.user.username}) accepted your request.`,
              1,
              now,
            ],
          );
        }
      });

      if (!peerBlocked) {
        hub.broadcastUserEvent(row.contact_user_id, {
          type: 'contact:accepted',
          userId: req.auth.userId,
          username: req.auth.user.username,
        });
      }

      return res.json({ accepted: true, contactId: row.contact_id });
    } catch (err) {
      next(err);
    }
  });

  router.post('/contacts/:contactId/reject', requireAuth, async (req, res, next) => {
    try {
      const row = await db.get(
        'SELECT contact_id, contact_user_id FROM contacts WHERE contact_id = $1 AND owner_user_id = $2',
        [req.params.contactId, req.auth.userId],
      );
      if (!row) {
        return res.status(404).json({ error: 'Contact request not found' });
      }

      await db.transaction(async (tx) => {
        await removeUnblockedMutualRows(tx, req.auth.userId, row.contact_user_id);
        await tx.run(
          'UPDATE notifications SET unread = 0 WHERE user_id = $1 AND related_contact_id = $2',
          [req.auth.userId, row.contact_id],
        );
      });

      return res.json({ rejected: true, contactId: row.contact_id });
    } catch (err) {
      next(err);
    }
  });

  router.patch('/contacts/:contactId', requireAuth, async (req, res, next) => {
    try {
      const parsed = patchContactSchema.safeParse(req.body);
      if (!parsed.success) {
        return res.status(400).json({ error: 'Invalid contact update' });
      }
      const existing = await db.get(
        `SELECT contact_id, contact_user_id, nickname, is_favourite, status, pre_block_status, was_accepted, transfer_permission
         FROM contacts WHERE contact_id = $1 AND owner_user_id = $2`,
        [req.params.contactId, req.auth.userId],
      );
      if (!existing) {
        return res.status(404).json({ error: 'Contact not found' });
      }

      const nextNickname = parsed.data.nickname !== undefined
        ? (parsed.data.nickname?.trim() || null)
        : existing.nickname;
      const nextFav = parsed.data.isFavourite !== undefined
        ? (parsed.data.isFavourite ? 1 : 0)
        : existing.is_favourite;
      const nextPerm = parsed.data.transferPermission || existing.transfer_permission;
      let nextStatus = existing.status;
      let nextPreBlockStatus = existing.pre_block_status;

      if (nextPerm === 'BLOCK') {
        if (existing.status !== 'BLOCKED') {
          nextPreBlockStatus = existing.status;
        }
        nextStatus = 'BLOCKED';
      } else if (existing.status === 'BLOCKED') {
        // Check whether the peer's reciprocal contact row still exists; if they deleted/rejected while blocked,
        // clean up this stale row on unblock instead of restoring a one-sided ACCEPTED state.
        const peerRow = await db.get(
          'SELECT status FROM contacts WHERE owner_user_id = $1 AND contact_user_id = $2',
          [existing.contact_user_id, req.auth.userId],
        );
        if (!peerRow) {
          await db.run('DELETE FROM contacts WHERE contact_id = $1', [existing.contact_id]);
          return res.json({
            contactId: existing.contact_id,
            status: 'REMOVED',
            deleted: true,
            permission: nextPerm,
          });
        }
        // Restore exact pre-block consent state; never forge ACCEPTED for unaccepted requests
        nextStatus = existing.pre_block_status || (existing.was_accepted ? 'ACCEPTED' : 'PENDING_OUTGOING');
        nextPreBlockStatus = null;
      }

      const now = new Date().toISOString();
      await db.run(
        `UPDATE contacts
         SET nickname = $1, is_favourite = $2, transfer_permission = $3, status = $4, pre_block_status = $5, updated_at = $6
         WHERE contact_id = $7`,
        [nextNickname, nextFav, nextPerm, nextStatus, nextPreBlockStatus, now, existing.contact_id],
      );

      return res.json({
        contactId: existing.contact_id,
        nickname: nextNickname,
        isFavourite: Boolean(nextFav),
        permission: nextPerm,
        status: nextStatus,
      });
    } catch (err) {
      next(err);
    }
  });

  router.delete('/contacts/:contactId', requireAuth, async (req, res, next) => {
    try {
      const existing = await db.get(
        'SELECT contact_id, contact_user_id FROM contacts WHERE contact_id = $1 AND owner_user_id = $2',
        [req.params.contactId, req.auth.userId],
      );
      if (!existing) {
        return res.status(404).json({ error: 'Contact not found' });
      }
      await db.transaction(async (tx) => {
        await removeUnblockedMutualRows(tx, req.auth.userId, existing.contact_user_id);
      });
      return res.json({ deleted: true, contactId: existing.contact_id });
    } catch (err) {
      next(err);
    }
  });

  return router;
}
