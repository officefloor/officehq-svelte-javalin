-- A crew keeps going when its lead leaves the sheet (is transferred away): it is left without a lead.
ALTER TABLE crew ALTER COLUMN lead_id SET NULL;
