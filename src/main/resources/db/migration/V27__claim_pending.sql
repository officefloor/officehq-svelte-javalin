-- A claim may now be PENDING: a clerk's settle of a claim whose due is above the clerk limit waits
-- there for a steward to approve it (SETTLED) or reject it (back to OPEN). The status's check is
-- widened by moving the status to a column with the new check.
ALTER TABLE claim ADD COLUMN status_now VARCHAR(10) DEFAULT 'DRAFT' NOT NULL
    CHECK (status_now IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'));
UPDATE claim SET status_now = status;
ALTER TABLE claim DROP COLUMN status;
ALTER TABLE claim ALTER COLUMN status_now RENAME TO status;
