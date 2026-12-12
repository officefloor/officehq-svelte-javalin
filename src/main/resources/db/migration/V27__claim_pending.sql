-- Approvals: a clerk's settling of a claim due above the clerk limit leaves it PENDING until a
-- steward approves it (SETTLED) or rejects it (back to OPEN). A PENDING claim counts like an OPEN
-- one. The status column is rebuilt with the wider check because H2 gave its check a generated name.
ALTER TABLE claim ADD COLUMN new_status VARCHAR(10) NOT NULL DEFAULT 'DRAFT'
    CHECK (new_status IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'));
UPDATE claim SET new_status = status;
ALTER TABLE claim DROP COLUMN status;
ALTER TABLE claim ALTER COLUMN new_status RENAME TO status;
