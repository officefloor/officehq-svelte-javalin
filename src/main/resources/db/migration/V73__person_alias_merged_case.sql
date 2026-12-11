-- A person merged in from another sheet by a transfer keeps their name as an alias even where it
-- differs only in case from an alias the person they merged into already had: an alias is now
-- unique per person as written (the app still refuses, regardless of case, an alias equal to any
-- other name or alias on the sheet).
ALTER TABLE person_alias DROP CONSTRAINT person_alias_unique;
ALTER TABLE person_alias ADD CONSTRAINT person_alias_unique UNIQUE (sheet_id, person_id, alias);
CREATE INDEX person_alias_key ON person_alias (sheet_id, alias_key);
