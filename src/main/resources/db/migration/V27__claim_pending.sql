-- A clerk's settle of a claim whose due is above the clerk limit puts it PENDING a steward's
-- approval (to SETTLED) or rejection (back to OPEN). The status check gains PENDING: the column is
-- replaced by one with the new check (the old check was created unnamed with the column, and
-- dropping the column drops it).
ALTER TABLE claim ADD COLUMN new_status VARCHAR(10) DEFAULT 'DRAFT' NOT NULL
    CHECK (new_status IN ('DRAFT', 'OPEN', 'PENDING', 'SETTLED', 'VOID'));
UPDATE claim SET new_status = status;
ALTER TABLE claim DROP COLUMN status;
ALTER TABLE claim ALTER COLUMN new_status RENAME TO status;
