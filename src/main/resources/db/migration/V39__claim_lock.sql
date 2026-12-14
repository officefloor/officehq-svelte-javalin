-- The user whose open claim editor locks the claim for everyone else; null when no editor holds it.
-- Released by a save or a cancel of that editor, and by any change of the sheet's today.
ALTER TABLE claim ADD COLUMN locked_by VARCHAR(200);
