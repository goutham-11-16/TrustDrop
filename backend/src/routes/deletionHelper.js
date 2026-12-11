import { newId } from '../security/crypto.js';

export const DELETION_GRACE_DAYS = 30;
const DELETION_GRACE_MS = DELETION_GRACE_DAYS * 24 * 60 * 60 * 1000;

/**
 * Shared transactional handler for both in-app authenticated deletion requests
 * (`POST /api/v1/auth/delete-request`) and Play Console public web form requests.
 *
 * - HISTORY_ONLY: immediately clears transfer_history + notifications.
 * - FULL_ACCOUNT: schedules permanent deletion 30 days in the future so returning
 *   users can log back in within 30 days to terminate the deletion and retain all data.
 */
export async function executeUserDataDeletion({
  db,
  hub,
  userId,
  scope = 'HISTORY_ONLY',
  currentJti = null,
  currentTokenExp = null,
}) {
  const nowMs = Date.now();
  const now = new Date(nowMs).toISOString();
  const requestId = newId('del');

  if (scope === 'HISTORY_ONLY') {
    const out = await db.transaction(async (tx) => {
      const h = await tx.run(
        'DELETE FROM transfer_history WHERE sender_user_id = $1 OR receiver_user_id = $1',
        [userId],
      );
      const n = await tx.run('DELETE FROM notifications WHERE user_id = $1', [userId]);
      return {
        deletedHistoryCount: h.changes ?? 0,
        deletedNotificationCount: n.changes ?? 0,
      };
    });
    return {
      requestId,
      scope: 'HISTORY_ONLY',
      accountDeleted: false,
      scheduledForPermanentDeletion: false,
      gracePeriodDays: DELETION_GRACE_DAYS,
      deletionScheduledFor: null,
      deletedHistoryCount: out.deletedHistoryCount,
      deletedNotificationCount: out.deletedNotificationCount,
      processedAt: now,
    };
  }

  const scheduledFor = new Date(nowMs + DELETION_GRACE_MS).toISOString();
  const deviceRows = await db.all('SELECT device_id FROM devices WHERE user_id = $1', [userId]);

  await db.transaction(async (tx) => {
    await tx.run(
      `UPDATE users
       SET deletion_requested_at = $1, deletion_scheduled_for = $2, updated_at = $3
       WHERE user_id = $4`,
      [now, scheduledFor, now, userId],
    );
    await tx.run(
      'UPDATE refresh_tokens SET revoked_at = $1 WHERE user_id = $2 AND revoked_at IS NULL',
      [now, userId],
    );
    if (currentJti && currentTokenExp) {
      const expIso = new Date(currentTokenExp * 1000).toISOString();
      await tx.run(
        `INSERT INTO revoked_tokens (jti, expires_at, revoked_at)
         VALUES ($1, $2, $3) ON CONFLICT (jti) DO NOTHING`,
        [currentJti, expIso, now],
      );
    }
    await tx.run(
      `INSERT INTO notifications (notification_id, user_id, kind, title, body, unread, created_at)
       VALUES ($1, $2, 'SECURITY', $3, $4, 1, $5)`,
      [
        newId('notif'),
        userId,
        'Account scheduled for deletion',
        `Your TrustDrop account is scheduled for permanent deletion in ${DELETION_GRACE_DAYS} days (${scheduledFor.slice(0, 10)}). Log back in anytime before then to cancel deletion.`,
        now,
      ],
    );
  });

  if (hub) {
    for (const d of deviceRows) {
      hub.disconnectDevice(d.device_id, 'Account scheduled for permanent deletion in 30 days');
    }
  }

  return {
    requestId,
    scope: 'FULL_ACCOUNT',
    accountDeleted: false,
    scheduledForPermanentDeletion: true,
    gracePeriodDays: DELETION_GRACE_DAYS,
    deletionRequestedAt: now,
    deletionScheduledFor: scheduledFor,
    processedAt: now,
  };
}

/**
 * Called whenever a user authenticates or restores within the 30-day grace window.
 * Automatically terminates the pending deletion request and preserves all data.
 */
export async function cancelScheduledDeletionOnLogin(db, userId, hub = null, fcm = null) {
  const row = await db.get(
    'SELECT deletion_scheduled_for FROM users WHERE user_id = $1',
    [userId],
  );
  if (!row || !row.deletion_scheduled_for) {
    return {
      expiredAndDeleted: false,
      deletionCancelledOnLogin: false,
      previousDeletionScheduledFor: null,
    };
  }
  const previousScheduledFor = row.deletion_scheduled_for;
  const scheduledMs = new Date(previousScheduledFor).getTime();
  if (Number.isFinite(scheduledMs) && scheduledMs <= Date.now()) {
    await purgeUserPermanently(db, userId, hub, fcm);
    return {
      expiredAndDeleted: true,
      deletionCancelledOnLogin: false,
      previousDeletionScheduledFor: previousScheduledFor,
    };
  }

  const now = new Date().toISOString();
  await db.transaction(async (tx) => {
    await tx.run(
      `UPDATE users
       SET deletion_requested_at = NULL, deletion_scheduled_for = NULL, updated_at = $1
       WHERE user_id = $2`,
      [now, userId],
    );
    await tx.run(
      `INSERT INTO notifications (notification_id, user_id, kind, title, body, unread, created_at)
       VALUES ($1, $2, 'SECURITY', $3, $4, 1, $5)`,
      [
        newId('notif'),
        userId,
        'Account deletion terminated',
        'Welcome back! Your 30-day account deletion request was cancelled on login and all your data remains intact.',
        now,
      ],
    );
  });
  return {
    expiredAndDeleted: false,
    deletionCancelledOnLogin: true,
    previousDeletionScheduledFor: previousScheduledFor,
  };
}

export async function purgeUserPermanently(db, userId, hub = null, fcm = null) {
  const userRow = await db.get('SELECT firebase_uid FROM users WHERE user_id = $1', [userId]);
  const devRows = await db.all('SELECT device_id FROM devices WHERE user_id = $1', [userId]);
  await db.transaction(async (tx) => {
    await tx.run(
      'DELETE FROM transfer_history WHERE sender_user_id = $1 OR receiver_user_id = $1',
      [userId],
    );
    await tx.run('DELETE FROM passkey_challenges WHERE user_id = $1', [userId]);
    await tx.run('DELETE FROM users WHERE user_id = $1', [userId]);
  });
  if (userRow?.firebase_uid && fcm?.deleteFirebaseAuthUser) {
    await fcm.deleteFirebaseAuthUser(userRow.firebase_uid).catch(() => {});
  }
  if (hub) {
    for (const d of devRows) {
      hub.disconnectDevice(d.device_id, 'Account permanently deleted after 30-day grace period');
    }
  }
}

/**
 * Permanently erases accounts whose 30-day scheduled deletion window has elapsed.
 */
export async function purgeExpiredScheduledDeletions(db, hub = null, fcm = null) {
  const now = new Date().toISOString();
  const dueUsers = await db.all(
    'SELECT user_id FROM users WHERE deletion_scheduled_for IS NOT NULL AND deletion_scheduled_for <= $1',
    [now],
  );
  for (const u of dueUsers) {
    await purgeUserPermanently(db, u.user_id, hub, fcm);
  }
  return dueUsers.length;
}
