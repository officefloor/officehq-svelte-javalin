-- A DRAFT claim can be deleted (DELETED) and, on the sheet's today it was deleted, restored to a
-- DRAFT. A DELETED claim counts nowhere. The status column is rebuilt with the wider check because
-- H2 gave its check a generated name.
ALTER TABLE claim ADD COLUMN new_status VARCHAR(10) NOT NULL DEFAULT 'DRAFT'
    CHECK (new_status IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'DELETED'));
UPDATE claim SET new_status = status;
ALTER TABLE claim DROP COLUMN status;
ALTER TABLE claim ALTER COLUMN new_status RENAME TO status;
