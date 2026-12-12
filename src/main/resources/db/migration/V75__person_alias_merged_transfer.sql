-- A transfer that merges the arriving person into one already on the sheet joins their aliases
-- to that person's as they are, so two aliases may now be equal as names are compared (an alias
-- equal to one the person already has). Aliases added on the sheet are still kept unique by the
-- application; the index stays for lookups.
DROP INDEX person_alias_key;
CREATE INDEX person_alias_key ON person_alias (sheet_id, alias_key);
