-- A crew whose lead leaves the sheet (a transfer) stays, with no lead: lead_id is then null.
ALTER TABLE crew ALTER COLUMN lead_id SET NULL;
