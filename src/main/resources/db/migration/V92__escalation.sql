-- The sheet's escalation gap: whole days, or NULL (off). Not dated. Reminding a claim whose previous
-- reminder was at least that many days before the sheet's today escalates it, once per claim ever.
ALTER TABLE sheet ADD COLUMN escalate_after INT NULL;
ALTER TABLE claim ADD COLUMN escalated BOOLEAN DEFAULT FALSE NOT NULL;
