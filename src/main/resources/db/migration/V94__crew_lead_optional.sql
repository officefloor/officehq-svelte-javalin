-- A crew may be left without a lead: when its lead is transferred off the sheet, the crew stays with
-- its members and no lead (lead_id NULL).
ALTER TABLE crew ALTER COLUMN lead_id SET NULL;
