-- A claim a clerk settles above the clerk limit goes to PENDING until a steward approves it
-- (SETTLED) or rejects it (back to OPEN). The status column's check (an unnamed constraint) gives
-- way to one that allows PENDING. A PENDING claim keeps its statement binding (stated,
-- stated_due) but shows its live figure while pending; a rejection makes the binding apply again.
ALTER TABLE claim ADD COLUMN status2 VARCHAR(10) DEFAULT 'DRAFT' NOT NULL;
UPDATE claim SET status2 = status;
ALTER TABLE claim DROP COLUMN status;
ALTER TABLE claim ALTER COLUMN status2 RENAME TO status;
ALTER TABLE claim ADD CONSTRAINT claim_status CHECK (status IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'));
