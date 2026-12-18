-- A transfer that merges a person into one already on the other sheet joins both people's aliases,
-- which may then hold the same alias twice (as names are compared). An alias added on its own is
-- still refused when it is already in use; that is checked when it is added.
DROP INDEX person_alias_sheet_key;
CREATE INDEX person_alias_sheet_key ON person_alias (sheet_id, alias_key);
