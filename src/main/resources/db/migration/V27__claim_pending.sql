-- A claim a clerk settles while its due is above the clerk limit goes to PENDING until a steward
-- approves it (SETTLED) or rejects it (back to OPEN). The status column is rebuilt with PENDING
-- among the statuses it allows: DRAFT -> OPEN -> SETTLED, OPEN -> PENDING -> SETTLED or OPEN, and
-- DRAFT, OPEN or PENDING -> VOID. A PENDING claim counts like an OPEN one.
ALTER TABLE claim ADD COLUMN status_new VARCHAR(10) DEFAULT 'DRAFT' NOT NULL
    CHECK (status_new IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'));
UPDATE claim SET status_new = status;
ALTER TABLE claim DROP COLUMN status;
ALTER TABLE claim ALTER COLUMN status_new RENAME TO status;
