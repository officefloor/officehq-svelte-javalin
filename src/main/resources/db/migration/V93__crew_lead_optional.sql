-- A crew may be left without a lead: when its lead leaves the sheet (transferred to another sheet), the crew
-- stays, with its members, and lead_id is null.
ALTER TABLE crew ALTER COLUMN lead_id SET NULL;
