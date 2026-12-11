-- The sheet's terms: the number of days after its date by which a claim is due. 14 unless changed.
ALTER TABLE sheet ADD COLUMN terms INT DEFAULT 14 NOT NULL;
