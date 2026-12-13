-- An OPEN or PENDING claim may be held: while held it leaves the live totals as a held person's claims do.
ALTER TABLE claim ADD COLUMN held BOOLEAN DEFAULT FALSE NOT NULL;
ALTER TABLE claim_history ADD COLUMN held BOOLEAN DEFAULT FALSE NOT NULL;
