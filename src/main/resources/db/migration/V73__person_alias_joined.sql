-- A transfer that merges the arriving person into one already on the sheet joins their aliases,
-- so one person may hold aliases equal as names are compared (say "Addie" and "addie"). Aliases
-- stay unique across people on a sheet, as names do: that is now checked by the app alone.
DROP INDEX person_alias_sheet_key;
CREATE INDEX person_alias_sheet_key ON person_alias (sheet_id, alias_key);
