-- The original capitalisation was not kept, so the emails stay lowercase.
ALTER TABLE users DROP CONSTRAINT IF EXISTS check_email_lowercase;
