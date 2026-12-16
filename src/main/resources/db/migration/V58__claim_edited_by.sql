-- The user who last edited a claim (through its form or its amount entry); four eyes keeps them
-- from settling or approving it, as its opener is kept.
ALTER TABLE claim ADD COLUMN edited_by VARCHAR(255);
