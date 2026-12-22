import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { DatabaseSync } from 'node:sqlite';
import pg from 'pg';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const SCHEMA_PATH = path.join(__dirname, 'sql', 'schema.sql');

function toSqliteQuery(sql, params) {
  const bound = [];
  const converted = sql.replace(/\$(\d+)/g, (_, idx) => {
    const val = params[Number(idx) - 1];
    bound.push(val === undefined ? null : val);
    return '?';
  });
  return { converted, bound };
}

function isLocalPgUrl(urlStr) {
  try {
    const parsed = new URL(urlStr);
    return ['localhost', '127.0.0.1', 'postgres', '::1'].includes(parsed.hostname.toLowerCase());
  } catch {
    return false;
  }
}

export function buildPgConnectionOptions(config) {
  const rawUrl = config.databaseUrl;
  const requireSsl = !isLocalPgUrl(rawUrl) && !/sslmode=disable/i.test(rawUrl);
  let connectionString = rawUrl;
  if (requireSsl) {
    try {
      const parsed = new URL(rawUrl);
      // pg-connection-string ignores passed `ssl.ca` if `sslmode=require` stays in the URL
      parsed.searchParams.delete('sslmode');
      parsed.searchParams.delete('uselibpqcompat');
      connectionString = parsed.toString();
    } catch {
      // keep raw connectionString if URL parsing fails
    }
  }
  const sslConfig = requireSsl
    ? {
        rejectUnauthorized: true,
        ...(config.pgCaCert ? { ca: config.pgCaCert } : {}),
      }
    : false;
  return { connectionString, sslConfig };
}

async function applySafeColumnMigrations(runner, dialect) {
  const safeStatements =
    dialect === 'postgres'
      ? [
          'ALTER TABLE tv_pair_sessions ADD COLUMN IF NOT EXISTS delivered_at TEXT',
          'ALTER TABLE tv_pair_sessions ADD COLUMN IF NOT EXISTS is_shared INTEGER NOT NULL DEFAULT 1',
          'ALTER TABLE contacts ADD COLUMN IF NOT EXISTS pre_block_status TEXT',
          'ALTER TABLE contacts ADD COLUMN IF NOT EXISTS was_accepted INTEGER NOT NULL DEFAULT 0',
          'ALTER TABLE contacts ADD COLUMN IF NOT EXISTS expires_at TEXT',
          'ALTER TABLE users ADD COLUMN IF NOT EXISTS recovery_key_hash TEXT',
          'ALTER TABLE users ADD COLUMN IF NOT EXISTS recovery_key_updated_at TEXT',
          'ALTER TABLE users ADD COLUMN IF NOT EXISTS google_sub TEXT',
          'ALTER TABLE users ADD COLUMN IF NOT EXISTS google_email TEXT',
          'ALTER TABLE users ADD COLUMN IF NOT EXISTS firebase_uid TEXT',
          'ALTER TABLE users ADD COLUMN IF NOT EXISTS deletion_requested_at TEXT',
          'ALTER TABLE users ADD COLUMN IF NOT EXISTS deletion_scheduled_for TEXT',
          'CREATE INDEX IF NOT EXISTS idx_users_deletion_scheduled ON users(deletion_scheduled_for)',
          'CREATE UNIQUE INDEX IF NOT EXISTS idx_users_google_sub ON users(google_sub)',
          'CREATE UNIQUE INDEX IF NOT EXISTS idx_users_firebase_uid ON users(firebase_uid)',
          'ALTER TABLE devices ADD COLUMN IF NOT EXISTS fcm_token TEXT',
          'ALTER TABLE devices ADD COLUMN IF NOT EXISTS fcm_updated_at TEXT',
          'ALTER TABLE quick_drop_sessions ADD COLUMN IF NOT EXISTS room_phrase TEXT',
          "ALTER TABLE quick_drop_sessions ADD COLUMN IF NOT EXISTS role TEXT NOT NULL DEFAULT 'receive'",
          'ALTER TABLE quick_drop_sessions ADD COLUMN IF NOT EXISTS file_summary_json TEXT',
          'CREATE UNIQUE INDEX IF NOT EXISTS idx_quick_drop_room_phrase ON quick_drop_sessions(room_phrase)',
        ]
      : [
          'ALTER TABLE tv_pair_sessions ADD COLUMN delivered_at TEXT',
          'ALTER TABLE tv_pair_sessions ADD COLUMN is_shared INTEGER NOT NULL DEFAULT 1',
          'ALTER TABLE contacts ADD COLUMN pre_block_status TEXT',
          'ALTER TABLE contacts ADD COLUMN was_accepted INTEGER NOT NULL DEFAULT 0',
          'ALTER TABLE contacts ADD COLUMN expires_at TEXT',
          'ALTER TABLE users ADD COLUMN recovery_key_hash TEXT',
          'ALTER TABLE users ADD COLUMN recovery_key_updated_at TEXT',
          'ALTER TABLE users ADD COLUMN google_sub TEXT',
          'ALTER TABLE users ADD COLUMN google_email TEXT',
          'ALTER TABLE users ADD COLUMN firebase_uid TEXT',
          'ALTER TABLE users ADD COLUMN deletion_requested_at TEXT',
          'ALTER TABLE users ADD COLUMN deletion_scheduled_for TEXT',
          'CREATE INDEX IF NOT EXISTS idx_users_deletion_scheduled ON users(deletion_scheduled_for)',
          'CREATE UNIQUE INDEX IF NOT EXISTS idx_users_google_sub ON users(google_sub)',
          'CREATE UNIQUE INDEX IF NOT EXISTS idx_users_firebase_uid ON users(firebase_uid)',
          'ALTER TABLE devices ADD COLUMN fcm_token TEXT',
          'ALTER TABLE devices ADD COLUMN fcm_updated_at TEXT',
          'ALTER TABLE quick_drop_sessions ADD COLUMN room_phrase TEXT',
          "ALTER TABLE quick_drop_sessions ADD COLUMN role TEXT NOT NULL DEFAULT 'receive'",
          'ALTER TABLE quick_drop_sessions ADD COLUMN file_summary_json TEXT',
          'CREATE UNIQUE INDEX IF NOT EXISTS idx_quick_drop_room_phrase ON quick_drop_sessions(room_phrase)',
        ];
  for (const stmt of safeStatements) {
    try {
      await runner.run(stmt);
    } catch {
      // column already exists on older SQLite files
    }
  }
}

/**
 * Unified database wrapper supporting SQLite (zero-setup local/single-node)
 * and PostgreSQL (Neon / Supabase / Docker Postgres when DATABASE_URL is set).
 */
export async function createDatabase(config) {
  const schemaSql = fs.readFileSync(SCHEMA_PATH, 'utf8');
  const usePostgres = Boolean(config.databaseUrl && /^postgres(ql)?:\/\//i.test(config.databaseUrl));

  if (usePostgres) {
    const { connectionString, sslConfig } = buildPgConnectionOptions(config);

    const isServerless = Boolean(process.env.VERCEL);
    const poolMax = config.pgPoolMax ?? (isServerless ? 1 : 4);
    const pool = new pg.Pool({
      connectionString,
      ssl: sslConfig,
      max: poolMax,
      idleTimeoutMillis: isServerless ? 3_000 : poolMax <= 4 ? 10_000 : 30_000,
      connectionTimeoutMillis: 10_000,
      keepAlive: true,
      keepAliveInitialDelayMillis: 10_000,
      allowExitOnIdle: isServerless,
    });
    pool.on('error', (err) => {
      console.error('[trustdrop-db] Unexpected PostgreSQL pool error:', err);
    });
    await pool.query(schemaSql).catch((err) => {
      // Ignore concurrent CREATE TABLE IF NOT EXISTS race on pg_type during parallel worker boot
      if (err?.code !== '23505') throw err;
    });

    async function queryWithSlotRetry(sql, params = []) {
      try {
        return await pool.query(sql, params);
      } catch (err) {
        if (err?.code === '53300') {
          await new Promise((resolve) => setTimeout(resolve, 120));
          return pool.query(sql, params);
        }
        throw err;
      }
    }

    let poolClosed = false;
    const runner = {
      dialect: 'postgres',
      async all(sql, params = []) {
        const res = await queryWithSlotRetry(sql, params);
        return res.rows;
      },
      async get(sql, params = []) {
        const res = await queryWithSlotRetry(sql, params);
        return res.rows[0] || null;
      },
      async run(sql, params = []) {
        const res = await pool.query(sql, params);
        return { changes: res.rowCount ?? 0 };
      },
      async ping() {
        await queryWithSlotRetry('SELECT 1 AS ok');
        return true;
      },
      async createPubSub(channel, onMessage) {
        const safeChannel = String(channel).replace(/[^a-zA-Z0-9_]/g, '');
        if (isServerless) {
          // Serverless lambdas do not hold persistent WebSockets; publish via pool without reserving a LISTEN socket.
          return {
            async publish(payloadObj) {
              await pool.query('SELECT pg_notify($1, $2)', [safeChannel, JSON.stringify(payloadObj)]);
            },
            async close() {},
          };
        }
        let subClient = null;
        let closed = false;

        async function connectSub() {
          if (closed) return;
          const client = new pg.Client({ connectionString, ssl: sslConfig });
          client.on('error', (err) => {
            if (!closed) {
              console.error('[trustdrop-pubsub] listener error:', err.message);
            }
          });
          client.on('end', () => {
            if (!closed) {
              setTimeout(() => connectSub().catch(() => {}), 2000).unref?.();
            }
          });
          client.on('notification', (msg) => {
            if (msg.channel === safeChannel && msg.payload) {
              try {
                onMessage(JSON.parse(msg.payload));
              } catch {
                // ignore malformed bus payload
              }
            }
          });
          await client.connect();
          await client.query(`LISTEN ${safeChannel}`);
          subClient = client;
        }

        await connectSub();
        return {
          async publish(payloadObj) {
            await pool.query('SELECT pg_notify($1, $2)', [safeChannel, JSON.stringify(payloadObj)]);
          },
          async close() {
            closed = true;
            if (subClient) {
              await subClient.end().catch(() => {});
              subClient = null;
            }
          },
        };
      },
      async cleanupExpired() {
        const now = new Date().toISOString();
        const stalePresence = new Date(Date.now() - 5 * 60_000).toISOString();
        await pool.query('DELETE FROM auth_challenges WHERE expires_at < $1', [now]);
        await pool.query('DELETE FROM tv_pair_sessions WHERE expires_at < $1', [now]);
        await pool.query('DELETE FROM refresh_tokens WHERE expires_at < $1', [now]);
        await pool.query('DELETE FROM revoked_tokens WHERE expires_at < $1', [now]);
        await pool.query('DELETE FROM ws_relay_queue WHERE expires_at < $1', [now]);
        await pool.query('DELETE FROM quick_drop_sessions WHERE expires_at < $1', [now]);
        await pool.query('DELETE FROM device_link_sessions WHERE expires_at < $1', [now]);
        await pool.query('DELETE FROM passkey_challenges WHERE expires_at < $1', [now]);
        await pool.query('DELETE FROM pending_transfer_offers WHERE expires_at < $1', [now]);
        await pool.query('DELETE FROM ws_online_devices WHERE updated_at < $1', [stalePresence]);
        await pool.query(
          "DELETE FROM contacts WHERE status IN ('PENDING_INCOMING', 'PENDING_OUTGOING') AND expires_at IS NOT NULL AND expires_at < $1",
          [now],
        );
        const dueUsers = await pool.query(
          'SELECT user_id FROM users WHERE deletion_scheduled_for IS NOT NULL AND deletion_scheduled_for <= $1',
          [now],
        );
        for (const u of dueUsers.rows) {
          await pool.query('DELETE FROM transfer_history WHERE sender_user_id = $1 OR receiver_user_id = $1', [u.user_id]);
          await pool.query('DELETE FROM passkey_challenges WHERE user_id = $1', [u.user_id]);
          await pool.query('DELETE FROM users WHERE user_id = $1', [u.user_id]);
        }
      },
      async transaction(fn) {
        const client = await pool.connect();
        try {
          await client.query('BEGIN');
          const tx = {
            async all(sql, params = []) {
              return (await client.query(sql, params)).rows;
            },
            async get(sql, params = []) {
              return (await client.query(sql, params)).rows[0] || null;
            },
            async run(sql, params = []) {
              const res = await client.query(sql, params);
              return { changes: res.rowCount ?? 0 };
            },
          };
          const out = await fn(tx);
          await client.query('COMMIT');
          return out;
        } catch (err) {
          await client.query('ROLLBACK');
          throw err;
        } finally {
          client.release();
        }
      },
      async close() {
        if (poolClosed) return;
        poolClosed = true;
        await pool.end();
      },
    };
    await applySafeColumnMigrations(runner, 'postgres');
    return runner;
  }

  // SQLite mode via Node 22 built-in node:sqlite
  if (config.sqlitePath !== ':memory:') {
    fs.mkdirSync(path.dirname(path.resolve(config.sqlitePath)), { recursive: true });
  }
  const db = new DatabaseSync(config.sqlitePath);
  db.exec('PRAGMA journal_mode = WAL;');
  db.exec('PRAGMA foreign_keys = ON;');
  db.exec(schemaSql);

  const txRunner = {
    async all(sql, params = []) {
      const { converted, bound } = toSqliteQuery(sql, params);
      return db.prepare(converted).all(...bound);
    },
    async get(sql, params = []) {
      const { converted, bound } = toSqliteQuery(sql, params);
      return db.prepare(converted).get(...bound) || null;
    },
    async run(sql, params = []) {
      const { converted, bound } = toSqliteQuery(sql, params);
      const res = db.prepare(converted).run(...bound);
      return { changes: Number(res.changes ?? 0) };
    },
  };

  const sqliteAdapter = {
    dialect: 'sqlite',
    ...txRunner,
    async ping() {
      db.prepare('SELECT 1 AS ok').get();
      return true;
    },
    async cleanupExpired() {
      const now = new Date().toISOString();
      const stalePresence = new Date(Date.now() - 5 * 60_000).toISOString();
      await txRunner.run('DELETE FROM auth_challenges WHERE expires_at < $1', [now]);
      await txRunner.run('DELETE FROM tv_pair_sessions WHERE expires_at < $1', [now]);
      await txRunner.run('DELETE FROM refresh_tokens WHERE expires_at < $1', [now]);
      await txRunner.run('DELETE FROM revoked_tokens WHERE expires_at < $1', [now]);
      await txRunner.run('DELETE FROM ws_relay_queue WHERE expires_at < $1', [now]);
      await txRunner.run('DELETE FROM quick_drop_sessions WHERE expires_at < $1', [now]);
      await txRunner.run('DELETE FROM device_link_sessions WHERE expires_at < $1', [now]);
      await txRunner.run('DELETE FROM passkey_challenges WHERE expires_at < $1', [now]);
      await txRunner.run('DELETE FROM pending_transfer_offers WHERE expires_at < $1', [now]);
      await txRunner.run('DELETE FROM ws_online_devices WHERE updated_at < $1', [stalePresence]);
      await txRunner.run(
        "DELETE FROM contacts WHERE status IN ('PENDING_INCOMING', 'PENDING_OUTGOING') AND expires_at IS NOT NULL AND expires_at < $1",
        [now],
      );
      const dueUsers = await txRunner.all(
        'SELECT user_id FROM users WHERE deletion_scheduled_for IS NOT NULL AND deletion_scheduled_for <= $1',
        [now],
      );
      for (const u of dueUsers) {
        await txRunner.run('DELETE FROM transfer_history WHERE sender_user_id = $1 OR receiver_user_id = $1', [u.user_id]);
        await txRunner.run('DELETE FROM passkey_challenges WHERE user_id = $1', [u.user_id]);
        await txRunner.run('DELETE FROM users WHERE user_id = $1', [u.user_id]);
      }
    },
    async transaction(fn) {
      db.exec('BEGIN IMMEDIATE');
      try {
        const out = await fn(txRunner);
        db.exec('COMMIT');
        return out;
      } catch (err) {
        db.exec('ROLLBACK');
        throw err;
      }
    },
    async close() {
      db.close();
    },
  };
  await applySafeColumnMigrations(sqliteAdapter, 'sqlite');
  return sqliteAdapter;
}
