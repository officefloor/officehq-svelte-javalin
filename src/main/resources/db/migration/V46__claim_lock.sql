-- The user whose open claim editor locks the claim for everyone else (NULL when it is not locked).
-- Taken at the edit button, released when the editor is saved or cancelled or the sheet's today changes.
ALTER TABLE claim ADD COLUMN locked_by VARCHAR(255);
