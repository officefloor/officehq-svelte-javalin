-- A claim may now be REVIEW: opening a claim whose due is above the sheet's review threshold in force
-- on its date holds it for a steward's review (to OPEN, numbered then). The status's check is widened
-- by moving the status to a column with the new check.
ALTER TABLE claim ADD COLUMN status_now VARCHAR(10) DEFAULT 'DRAFT' NOT NULL
    CHECK (status_now IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'DELETED', 'REVIEW'));
UPDATE claim SET status_now = status;
ALTER TABLE claim DROP COLUMN status;
ALTER TABLE claim ALTER COLUMN status_now RENAME TO status;
