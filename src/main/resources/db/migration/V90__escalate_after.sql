-- A sheet's escalation gap (null: off; undated). Reminding a claim whose previous reminder was at least
-- that many days before the sheet's today escalates it, once per claim ever (claim.escalated).
ALTER TABLE sheet ADD COLUMN escalate_after INT;
ALTER TABLE claim ADD COLUMN escalated BOOLEAN DEFAULT FALSE NOT NULL;
