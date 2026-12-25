-- Add rotated_at so a token replaced by a refresh can be told apart from one
-- revoked by a logout or reuse detection (revoked_at is set in every case).
-- A just-rotated token may be retried briefly in case the reply was lost.
ALTER TABLE refresh_tokens ADD COLUMN rotated_at TIMESTAMP WITH TIME ZONE;

COMMENT ON COLUMN refresh_tokens.rotated_at IS 'When this token was replaced by a refresh; NULL if it is still active or was revoked by a logout or reuse detection. revoked_at is always set alongside it.';
