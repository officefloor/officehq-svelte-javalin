-- The sheet's escalation gap in days (blank: off), and whether a claim was ever escalated.
ALTER TABLE sheet ADD COLUMN escalate_after INT;
ALTER TABLE claim ADD COLUMN escalated BOOLEAN DEFAULT FALSE NOT NULL;
