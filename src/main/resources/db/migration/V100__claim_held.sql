-- Whether a claim is held: an OPEN or PENDING held claim counts in no live total unless a statement binds its figure.
ALTER TABLE claim ADD COLUMN held BOOLEAN DEFAULT FALSE NOT NULL;
