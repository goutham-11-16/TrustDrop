import { newId } from '../security/crypto.js';

/**
 * Shared transactional handler for both in-app authenticated deletion requests
 * (`POST /api/v1/auth/delete-request`) and Play Console public web form requests.
 */
export async function executeUserDataDeletion({
  db,
  hub,
  userId,
  scope = 'HISTORY_ONLY',
  currentJti = null,
  currentTokenExp = null,
}) {
  const now = new Date().toISOString();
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
      deletedHistoryCount: out.deletedHistoryCount,
      deletedNotificationCount: out.deletedNotificationCount,
      processedAt: now,
    };
  }

  const deviceRows = await db.all('SELECT device_id FROM devices WHERE user_id = $1', [userId]);

  await db.transaction(async (tx) => {
    await tx.run(
      'DELETE FROM transfer_history WHERE sender_user_id = $1 OR receiver_user_id = $1',
      [userId],
    );
    if (currentJti && currentTokenExp) {
      const expIso = new Date(currentTokenExp * 1000).toISOString();
      await tx.run(
        `INSERT INTO revoked_tokens (jti, expires_at, revoked_at)
         VALUES ($1, $2, $3) ON CONFLICT (jti) DO NOTHING`,
        [currentJti, expIso, now],
      );
    }
    await tx.run('DELETE FROM passkey_challenges WHERE user_id = $1', [userId]);
    await tx.run('DELETE FROM users WHERE user_id = $1', [userId]);
  });

  if (hub) {
    for (const d of deviceRows) {
      hub.disconnectDevice(d.device_id, 'Account deleted by user request');
    }
  }

  return {
    requestId,
    scope: 'FULL_ACCOUNT',
    accountDeleted: true,
    processedAt: now,
  };
}
