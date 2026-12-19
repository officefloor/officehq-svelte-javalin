-- The sheet's escalation gap: a whole number of days; reminding a claim whose previous reminder was
-- at least that many days before the sheet's today escalates it (ESCALATE). NULL for off. Not dated.
ALTER TABLE sheet ADD COLUMN escalate_after INT;
-- A claim is escalated at most once ever: TRUE once its ESCALATE line has been written.
ALTER TABLE claim ADD COLUMN escalated BOOLEAN DEFAULT FALSE NOT NULL;
