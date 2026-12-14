-- A transfer that merges the arriving person into one of the sheet's people joins their aliases, so
-- two aliases on the sheet may now be the same as names are compared (e.g. "Addie" and "addie" on
-- the one person). The server still refuses an added alias already in use on the sheet; the store
-- keeps a person's aliases unique as typed.
DROP INDEX person_alias_sheet_key;
CREATE INDEX person_alias_sheet_key ON person_alias (sheet_id, alias_key);
CREATE UNIQUE INDEX person_alias_person_alias ON person_alias (person_id, alias);
