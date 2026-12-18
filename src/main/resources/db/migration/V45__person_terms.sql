-- A person may have their own terms (whole days after a claim's date it is due by); null for none,
-- when their grade's terms (else the sheet's) apply. They are not dated: they apply on any date.
ALTER TABLE person ADD COLUMN terms INT;
