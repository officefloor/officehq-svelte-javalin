-- A claim a clerk settles while its due is above the clerk limit goes to PENDING instead: a steward
-- (not its opener) approves it to SETTLED, or rejects it back to OPEN. A PENDING claim counts like an
-- OPEN one, but is not bound by a statement while pending (it shows and totals its live figure).
ALTER TABLE claim ADD COLUMN status_new VARCHAR(10) NOT NULL DEFAULT 'DRAFT'
    CHECK (status_new IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'));
UPDATE claim SET status_new = status;
ALTER TABLE claim DROP COLUMN status;
ALTER TABLE claim ALTER COLUMN status_new RENAME TO status;
