-- A person merged in from another sheet keeps every alias they bring, so a person may hold aliases that
-- differ only in case (one of theirs and one arriving). That an alias names no one else, as names are
-- compared, is still checked on write; the store keeps only exact repeats out.
DROP INDEX person_alias_sheet_key;
CREATE UNIQUE INDEX person_alias_sheet_key ON person_alias (sheet_id, alias);
