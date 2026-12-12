-- The terms: the number of days after its date by which a claim is due (its due-by).
ALTER TABLE sheet ADD COLUMN terms INT NOT NULL DEFAULT 14;
