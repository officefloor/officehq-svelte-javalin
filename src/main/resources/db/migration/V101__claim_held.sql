-- An OPEN or PENDING claim may be held (and released): while held and not bound by a statement it
-- counts in no live total, as a held person's claims do.
ALTER TABLE claim ADD COLUMN held BOOLEAN DEFAULT FALSE NOT NULL;
