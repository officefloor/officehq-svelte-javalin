-- A person merged in by a transfer keeps every name and alias they arrive with, so one person's
-- aliases may now repeat as names are compared (their own "addie" beside "Addie"). The app still
-- refuses an added alias equal to any name or alias on the sheet (checked under the sheet's lock).
ALTER TABLE person_alias DROP CONSTRAINT person_alias_unique;
CREATE INDEX person_alias_key ON person_alias (sheet_id, alias_key);
