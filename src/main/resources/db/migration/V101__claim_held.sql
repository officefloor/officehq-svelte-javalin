-- An OPEN or PENDING claim can be held (and released): a held claim leaves the live totals exactly
-- as a held person's claims do (one bound by a statement stays in).
ALTER TABLE claim ADD COLUMN held BOOLEAN DEFAULT FALSE NOT NULL;
