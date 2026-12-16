-- A transfer merging a person into one already on the sheet joins their aliases, so a person may
-- carry aliases equal without regard to case (Addie and addie). An alias added by hand is still
-- refused when it equals any name or alias on the sheet, checked in code.
ALTER TABLE person_alias DROP CONSTRAINT person_alias_once;
CREATE INDEX person_alias_key ON person_alias (sheet_id, alias_key);
