-- The sheet's escalation gap (whole days; null: off; not dated). Reminding a claim whose previous
-- reminder was at least that many days before the sheet's today writes an ESCALATE line after the
-- REMIND line, once per claim ever: the claim's escalated mark records that it was.
ALTER TABLE sheet ADD COLUMN escalate_after INT;
ALTER TABLE claim ADD COLUMN escalated BOOLEAN DEFAULT FALSE NOT NULL;
