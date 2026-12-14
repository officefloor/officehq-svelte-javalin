-- A steward may archive a sheet: an archived sheet stays visible and every change to it is refused.
ALTER TABLE sheet ADD COLUMN archived BOOLEAN NOT NULL DEFAULT FALSE;
