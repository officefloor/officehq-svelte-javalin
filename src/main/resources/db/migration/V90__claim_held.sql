-- A hold on a claim itself: while held, an OPEN claim that no statement binds counts in no live
-- total, exactly as a claim dated within one of its person's holds. Only an OPEN or PENDING claim
-- is held or released; a held claim stays held through later status changes.
ALTER TABLE claim ADD COLUMN held BOOLEAN DEFAULT FALSE NOT NULL;
