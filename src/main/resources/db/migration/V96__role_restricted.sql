-- A fourth role, restricted: sees on the people list only the people of the crews they lead or belong
-- to (by a person with the user's name) and that person; acts as a clerk otherwise.
ALTER TABLE sheet_role DROP CONSTRAINT sheet_role_role;
ALTER TABLE sheet_role ADD CONSTRAINT sheet_role_role CHECK (role IN ('clerk', 'steward', 'viewer', 'restricted'));
