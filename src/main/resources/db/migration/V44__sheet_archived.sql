-- An archived sheet: everything stays visible and every change is refused.
ALTER TABLE sheet ADD COLUMN archived BOOLEAN NOT NULL DEFAULT FALSE;
