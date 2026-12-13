-- The sheet's terms: a claim is due by its date plus this many days. 14 unless changed.
ALTER TABLE sheet ADD COLUMN terms INT NOT NULL DEFAULT 14;
