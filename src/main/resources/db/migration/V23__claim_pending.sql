-- A claim may be PENDING: a clerk's settle of a claim whose due is above the clerk limit leaves it
-- PENDING until a steward approves it (SETTLED) or rejects it (back to OPEN). A PENDING claim counts
-- like an OPEN one. The status column is rebuilt to widen its check (the old check has no name).
ALTER TABLE claim ADD COLUMN status_new VARCHAR(10) DEFAULT 'DRAFT' NOT NULL
    CHECK (status_new IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'));
UPDATE claim SET status_new = status;
ALTER TABLE claim DROP COLUMN status;
ALTER TABLE claim ALTER COLUMN status_new RENAME TO status;
