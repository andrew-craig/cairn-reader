-- The same address in any capitalisation is the same account. Lowercase the
-- stored emails and reject any other form from here on.
--
-- Accounts that differ only by case are never merged, renamed or deleted: the
-- migration stops and the operator decides. The whole file runs as one
-- transaction, so nothing is changed in that case. golang-migrate still marks
-- version 10 dirty, hence the recovery step in the message, which goes to the
-- logs and so must not contain email addresses.
DO $$
DECLARE
    clashes INTEGER;
BEGIN
    SELECT COUNT(*) INTO clashes FROM (
        SELECT 1 FROM users WHERE email IS NOT NULL GROUP BY lower(email) HAVING COUNT(*) > 1
    ) AS clashing;

    IF clashes > 0 THEN
        RAISE EXCEPTION 'migration 000010 stopped and changed no accounts: % email address(es) are used by more than one account, differing only by capitalisation. To list the accounts: SELECT lower(email), array_agg(id) FROM users WHERE email IS NOT NULL GROUP BY lower(email) HAVING COUNT(*) > 1; Resolve each one, then run: UPDATE schema_migrations SET version = 9, dirty = false; and start the service again. See migrations/README.md', clashes;
    END IF;
END $$;

-- The updated_at trigger fires for the rows changed here, as for any change.
UPDATE users SET email = lower(email) WHERE email <> lower(email);

-- NULL emails (device-only accounts) pass a CHECK.
ALTER TABLE users ADD CONSTRAINT check_email_lowercase CHECK (email = lower(email));
