-- A steward's flag on a person: a reason in force while the sheet's today is on or before its
-- until-date (inclusive). While in force only a steward may open the person's claims. A new flag
-- replaces the one before.
ALTER TABLE person ADD COLUMN flag_reason VARCHAR(500);
ALTER TABLE person ADD COLUMN flag_until DATE;
