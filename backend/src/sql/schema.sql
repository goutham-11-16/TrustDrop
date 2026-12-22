-- TrustDrop relational schema (compatible with both PostgreSQL and SQLite)

CREATE TABLE IF NOT EXISTS users (
  user_id TEXT PRIMARY KEY,
  username TEXT NOT NULL UNIQUE,
  username_lower TEXT NOT NULL UNIQUE,
  display_name TEXT NOT NULL,
  invite_code TEXT NOT NULL UNIQUE,
  profile_image TEXT,
  google_sub TEXT,
  google_email TEXT,
  firebase_uid TEXT,
  deletion_requested_at TEXT,
  deletion_scheduled_for TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS devices (
  device_id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
  device_name TEXT NOT NULL,
  device_type TEXT NOT NULL, -- PHONE | ANDROID_TV | DESKTOP
  public_key TEXT NOT NULL,
  public_key_fingerprint TEXT NOT NULL,
  last_seen TEXT NOT NULL,
  created_at TEXT NOT NULL,
  revoked_at TEXT
);

CREATE INDEX IF NOT EXISTS idx_devices_user_id ON devices(user_id);

CREATE TABLE IF NOT EXISTS auth_challenges (
  challenge_id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
  device_id TEXT NOT NULL REFERENCES devices(device_id) ON DELETE CASCADE,
  nonce TEXT NOT NULL,
  expires_at TEXT NOT NULL,
  used_at TEXT
);

CREATE TABLE IF NOT EXISTS refresh_tokens (
  token_id TEXT PRIMARY KEY,
  family_id TEXT NOT NULL,
  user_id TEXT NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
  device_id TEXT NOT NULL REFERENCES devices(device_id) ON DELETE CASCADE,
  token_hash TEXT NOT NULL UNIQUE,
  expires_at TEXT NOT NULL,
  revoked_at TEXT,
  replaced_by_id TEXT,
  created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_refresh_tokens_family ON refresh_tokens(family_id);
CREATE INDEX IF NOT EXISTS idx_refresh_tokens_device ON refresh_tokens(device_id);

CREATE TABLE IF NOT EXISTS revoked_tokens (
  jti TEXT PRIMARY KEY,
  expires_at TEXT NOT NULL,
  revoked_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_revoked_tokens_expires ON revoked_tokens(expires_at);

CREATE TABLE IF NOT EXISTS tv_pair_sessions (
  pair_token TEXT PRIMARY KEY,
  tv_name TEXT NOT NULL,
  tv_device_id TEXT NOT NULL,
  tv_public_key TEXT NOT NULL,
  is_shared INTEGER NOT NULL DEFAULT 1,
  claimed_by_user_id TEXT,
  claimed_at TEXT,
  delivered_at TEXT,
  expires_at TEXT NOT NULL,
  created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS shared_device_access (
  device_id TEXT NOT NULL REFERENCES devices(device_id) ON DELETE CASCADE,
  user_id TEXT NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
  granted_by_user_id TEXT NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
  role TEXT NOT NULL DEFAULT 'MEMBER',
  created_at TEXT NOT NULL,
  PRIMARY KEY (device_id, user_id)
);

CREATE INDEX IF NOT EXISTS idx_shared_device_user ON shared_device_access(user_id);

CREATE TABLE IF NOT EXISTS contacts (
  contact_id TEXT PRIMARY KEY,
  owner_user_id TEXT NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
  contact_user_id TEXT NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
  nickname TEXT,
  is_favourite INTEGER NOT NULL DEFAULT 0,
  status TEXT NOT NULL, -- ACCEPTED | PENDING_INCOMING | PENDING_OUTGOING | BLOCKED
  pre_block_status TEXT,
  was_accepted INTEGER NOT NULL DEFAULT 0,
  transfer_permission TEXT NOT NULL DEFAULT 'ASK_EVERY_TIME', -- ALWAYS_ACCEPT | ASK_EVERY_TIME | BLOCK
  expires_at TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL,
  UNIQUE(owner_user_id, contact_user_id)
);

CREATE INDEX IF NOT EXISTS idx_contacts_owner ON contacts(owner_user_id);
CREATE INDEX IF NOT EXISTS idx_contacts_peer ON contacts(contact_user_id);

CREATE TABLE IF NOT EXISTS groups (
  group_id TEXT PRIMARY KEY,
  owner_user_id TEXT NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
  group_name TEXT NOT NULL,
  description TEXT NOT NULL DEFAULT '',
  group_image TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS group_members (
  group_id TEXT NOT NULL REFERENCES groups(group_id) ON DELETE CASCADE,
  user_id TEXT NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
  role TEXT NOT NULL, -- OWNER | ADMIN | MEMBER
  joined_at TEXT NOT NULL,
  PRIMARY KEY (group_id, user_id)
);

CREATE INDEX IF NOT EXISTS idx_group_members_user ON group_members(user_id);

CREATE TABLE IF NOT EXISTS transfer_history (
  transfer_id TEXT PRIMARY KEY,
  sender_user_id TEXT NOT NULL,
  receiver_user_id TEXT NOT NULL,
  sender_device_id TEXT NOT NULL,
  receiver_device_id TEXT NOT NULL,
  file_name TEXT NOT NULL,
  file_size_bytes BIGINT NOT NULL,
  sha256_hash TEXT NOT NULL,
  transfer_path TEXT NOT NULL, -- LAN_DIRECT | WEBRTC_P2P | TURN_RELAY
  status TEXT NOT NULL, -- COMPLETED | FAILED | CANCELLED
  sha256_verified INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_transfer_history_users
  ON transfer_history(sender_user_id, receiver_user_id, created_at);
CREATE INDEX IF NOT EXISTS idx_transfer_history_receiver
  ON transfer_history(receiver_user_id, created_at);
CREATE INDEX IF NOT EXISTS idx_transfer_history_sender
  ON transfer_history(sender_user_id, created_at);

CREATE TABLE IF NOT EXISTS notifications (
  notification_id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
  kind TEXT NOT NULL, -- FRIEND_REQUEST | INCOMING_TRANSFER | TRANSFER_DONE | DEVICE_ALERT | GROUP_INVITE
  title TEXT NOT NULL,
  body TEXT NOT NULL,
  related_contact_id TEXT,
  unread INTEGER NOT NULL DEFAULT 1,
  created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_notifications_user ON notifications(user_id, unread, created_at);

CREATE TABLE IF NOT EXISTS ws_online_devices (
  device_id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  server_id TEXT NOT NULL,
  updated_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_ws_online_server ON ws_online_devices(server_id);

CREATE TABLE IF NOT EXISTS ws_relay_queue (
  msg_id TEXT PRIMARY KEY,
  target_device_id TEXT NOT NULL,
  payload_json TEXT NOT NULL,
  expires_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_ws_relay_expires ON ws_relay_queue(expires_at);

CREATE TABLE IF NOT EXISTS quick_drop_sessions (
  quick_token TEXT PRIMARY KEY,
  room_phrase TEXT,
  role TEXT NOT NULL DEFAULT 'receive',
  file_summary_json TEXT,
  receiver_user_id TEXT NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
  receiver_device_id TEXT NOT NULL REFERENCES devices(device_id) ON DELETE CASCADE,
  expires_at TEXT NOT NULL,
  created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_quick_drop_expires ON quick_drop_sessions(expires_at);

CREATE TABLE IF NOT EXISTS device_link_sessions (
  link_id TEXT PRIMARY KEY,
  link_token TEXT NOT NULL UNIQUE,
  link_code TEXT NOT NULL UNIQUE,
  device_name TEXT NOT NULL,
  device_type TEXT NOT NULL,
  public_key TEXT NOT NULL,
  public_key_fingerprint TEXT NOT NULL,
  approved_by_user_id TEXT,
  approved_device_id TEXT,
  approved_at TEXT,
  delivered_at TEXT,
  expires_at TEXT NOT NULL,
  created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_device_link_expires ON device_link_sessions(expires_at);

CREATE TABLE IF NOT EXISTS passkey_credentials (
  credential_id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES users(user_id) ON DELETE CASCADE,
  public_key_spki TEXT NOT NULL,
  alg INTEGER NOT NULL DEFAULT -7,
  sign_count BIGINT NOT NULL DEFAULT 0,
  label TEXT NOT NULL DEFAULT 'Android Passkey',
  created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_passkeys_user ON passkey_credentials(user_id);

CREATE TABLE IF NOT EXISTS passkey_challenges (
  challenge_id TEXT PRIMARY KEY,
  user_id TEXT,
  flow TEXT NOT NULL, -- REGISTER | LOGIN
  challenge TEXT NOT NULL,
  rp_id TEXT NOT NULL,
  expires_at TEXT NOT NULL,
  used_at TEXT,
  created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS pending_transfer_offers (
  transfer_id TEXT PRIMARY KEY,
  sender_user_id TEXT NOT NULL,
  sender_device_id TEXT NOT NULL,
  target_user_id TEXT NOT NULL,
  target_device_id TEXT NOT NULL,
  offer_json TEXT NOT NULL,
  expires_at TEXT NOT NULL,
  created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_pending_offers_target ON pending_transfer_offers(target_device_id, expires_at);
