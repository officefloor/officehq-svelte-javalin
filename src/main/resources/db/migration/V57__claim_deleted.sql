-- A DRAFT claim may be DELETED: it counts nowhere and can only be restored to DRAFT, on the same
-- sheet-today it was deleted. The status column is rebuilt to widen its check (the check has no name).
ALTER TABLE claim ADD COLUMN status_new VARCHAR(10) DEFAULT 'DRAFT' NOT NULL
    CHECK (status_new IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID', 'DELETED'));
UPDATE claim SET status_new = status;
ALTER TABLE claim DROP COLUMN status;
ALTER TABLE claim ALTER COLUMN status_new RENAME TO status;
