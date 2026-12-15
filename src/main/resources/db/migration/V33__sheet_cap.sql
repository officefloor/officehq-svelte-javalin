-- A sheet's cap: the most a person's due-total can be (two decimals); null means none. A person whose
-- figures add up to more shows the cap as their due-total and the difference as their excess.
ALTER TABLE sheet ADD COLUMN due_cap DECIMAL(12, 2);
