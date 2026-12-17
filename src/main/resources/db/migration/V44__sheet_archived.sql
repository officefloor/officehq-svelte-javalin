-- A steward can archive a sheet: everything stays visible and every change to it is refused.
ALTER TABLE sheet ADD COLUMN archived BOOLEAN NOT NULL DEFAULT FALSE;
