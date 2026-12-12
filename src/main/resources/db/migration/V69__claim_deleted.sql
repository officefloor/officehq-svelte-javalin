-- A DRAFT claim can be deleted (DELETED) and, on the same sheet-today, restored to a DRAFT. The
-- status check gains DELETED: the column is replaced by one with the new check, as in V27.
ALTER TABLE claim ADD COLUMN new_status VARCHAR(10) DEFAULT 'DRAFT' NOT NULL
    CHECK (new_status IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'DELETED'));
UPDATE claim SET new_status = status;
ALTER TABLE claim DROP COLUMN status;
ALTER TABLE claim ALTER COLUMN new_status RENAME TO status;
