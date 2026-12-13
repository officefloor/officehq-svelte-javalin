-- A transfer that merges the arriving person into one already on the sheet joins their aliases as
-- they are, so an alias may now equal another of the same person's (as names are compared). The
-- uniqueness of an alias typed on a sheet is checked when it is saved.
ALTER TABLE person_alias DROP CONSTRAINT person_alias_unique;
CREATE INDEX person_alias_key ON person_alias (sheet_id, alias_key);
