-- The user whose open editor locks the claim for everyone else: taken by the edit button, given
-- up when the editor is saved or cancelled, and on every claim of the sheet when its today
-- changes. NULL: no one is editing it.
ALTER TABLE claim ADD COLUMN locked_by VARCHAR(255);
