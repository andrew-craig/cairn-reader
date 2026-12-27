ALTER TABLE users RENAME COLUMN device_id TO expo_device_id;
ALTER TABLE users RENAME CONSTRAINT users_device_id_key TO users_expo_device_id_key;
ALTER INDEX idx_users_device_id RENAME TO idx_users_expo_device_id;

COMMENT ON COLUMN users.expo_device_id IS 'Expo Application Installation ID - NULL for email-only accounts';
