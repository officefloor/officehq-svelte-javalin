-- A person may have their own terms (days); NULL means none, and their claims take the terms of
-- their grade (or the sheet's). A claim's due-by is fixed when it is created.
ALTER TABLE person ADD COLUMN terms INT;
