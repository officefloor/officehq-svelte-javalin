-- The user whose open claim editor locks the claim for everyone else; NULL when no editor holds it.
-- Released when the editor is saved or cancelled, or the sheet's today changes.
ALTER TABLE claim ADD COLUMN locked_by VARCHAR(250);
