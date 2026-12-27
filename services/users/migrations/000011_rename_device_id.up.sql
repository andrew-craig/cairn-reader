-- Rename the device ID column, which no longer holds an Expo installation ID.
-- Renaming in place keeps every existing account's device ID; the check
-- constraint check_account_type follows the column automatically.
ALTER TABLE users RENAME COLUMN expo_device_id TO device_id;
ALTER TABLE users RENAME CONSTRAINT users_expo_device_id_key TO users_device_id_key;
ALTER INDEX idx_users_expo_device_id RENAME TO idx_users_device_id;

COMMENT ON COLUMN users.device_id IS 'Device ID (iOS identifierForVendor or Android ANDROID_ID) - NULL for email-only accounts';
