-- A clerk's settling of a claim above the clerk limit puts it in PENDING, awaiting a steward's
-- approval (SETTLED) or rejection (back to OPEN). The status's CHECK is widened by moving the
-- status to a new column: dropping the old column drops its check.
ALTER TABLE claim ADD COLUMN status_new VARCHAR(10) DEFAULT 'DRAFT' NOT NULL
    CHECK (status_new IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'));
UPDATE claim SET status_new = status;
ALTER TABLE claim DROP COLUMN status;
ALTER TABLE claim ALTER COLUMN status_new RENAME TO status;
