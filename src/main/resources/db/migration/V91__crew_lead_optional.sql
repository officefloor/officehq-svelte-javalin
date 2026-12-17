-- A crew keeps its members when its lead leaves the sheet (transferred): it then has no lead.
ALTER TABLE crew ALTER COLUMN lead_id SET NULL;
