-- A DRAFT claim may be deleted (DELETED), and restored to DRAFT on the sheet-today it was deleted.
-- The status's CHECK is widened by moving the status to a new column: dropping the old column
-- drops its check.
ALTER TABLE claim ADD COLUMN status_new VARCHAR(10) DEFAULT 'DRAFT' NOT NULL
    CHECK (status_new IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'DELETED'));
UPDATE claim SET status_new = status;
ALTER TABLE claim DROP COLUMN status;
ALTER TABLE claim ALTER COLUMN status_new RENAME TO status;
