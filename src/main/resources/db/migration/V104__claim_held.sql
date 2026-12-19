-- Whether an OPEN or PENDING claim is held: a held claim not bound by a statement counts in no live total, as a held person's do.
ALTER TABLE claim ADD COLUMN held BOOLEAN DEFAULT FALSE NOT NULL;
