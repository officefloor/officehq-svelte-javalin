-- Escalation gap (a whole number of days; NULL is blank: off; not dated): reminding a claim whose
-- previous reminder was at least that many days before the sheet's today escalates it, once per claim.
ALTER TABLE sheet ADD COLUMN escalate_after INT;
ALTER TABLE claim ADD COLUMN escalated BOOLEAN DEFAULT FALSE NOT NULL;
