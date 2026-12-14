-- A person's own terms: the days after a claim's date it is due by, a whole number 0 or more, or
-- NULL for none (the terms of their grade, else the sheet's terms, apply). They take precedence when
-- a claim's due-by is fixed at its creation.
ALTER TABLE person ADD COLUMN terms INT CHECK (terms IS NULL OR terms >= 0);
