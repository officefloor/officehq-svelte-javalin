-- A DRAFT claim may now be DELETED (and restored to DRAFT on the same sheet-today). The status's
-- check is widened by moving the status to a column with the new check.
ALTER TABLE claim ADD COLUMN status_now VARCHAR(10) DEFAULT 'DRAFT' NOT NULL
    CHECK (status_now IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'DELETED'));
UPDATE claim SET status_now = status;
ALTER TABLE claim DROP COLUMN status;
ALTER TABLE claim ALTER COLUMN status_now RENAME TO status;
