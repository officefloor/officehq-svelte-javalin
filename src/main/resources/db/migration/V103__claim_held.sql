-- An OPEN or PENDING claim can be held: while held (and still live) it leaves every live total, as a
-- held person's claims do; a figure bound by a statement stays in.
ALTER TABLE claim ADD COLUMN held BOOLEAN DEFAULT FALSE NOT NULL;
