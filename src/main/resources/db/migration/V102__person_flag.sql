-- A person's flag, set by a steward: a reason and an until date (inclusive). While the sheet's today
-- is on or before the until date the reason shows and only a steward may open the person's claims.
ALTER TABLE person ADD COLUMN flag_reason VARCHAR(500);
ALTER TABLE person ADD COLUMN flag_until DATE;
