-- A crew may be left without a lead: transferring its lead to another sheet leaves the crew leadless
-- (lead_id NULL), its members still in it.
ALTER TABLE crew ALTER COLUMN lead_id SET NULL;
