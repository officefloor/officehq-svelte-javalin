-- A crew keeps going when its lead leaves the sheet (a transfer): it then has no lead (null) and
-- keeps its members.
ALTER TABLE crew ALTER COLUMN lead_id SET NULL;
