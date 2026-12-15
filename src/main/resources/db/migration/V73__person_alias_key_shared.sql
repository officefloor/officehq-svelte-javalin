-- A transfer that merges the arriving person into one already on the sheet joins their aliases, which may
-- share a key with one the other already has (Addie and addie): an alias key is no longer unique on a sheet.
-- The server still refuses an alias anyone on the sheet already has as a name or alias.
DROP INDEX person_alias_sheet_key;
CREATE INDEX person_alias_sheet_key ON person_alias (sheet_id, alias_key);
