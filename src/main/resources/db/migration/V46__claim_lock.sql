-- The user whose open editor locks the claim for everyone else; null while no editor holds it.
-- Released when the editor is saved or cancelled, and for every claim of a sheet when its today changes.
ALTER TABLE claim ADD COLUMN locked_by VARCHAR(200);
