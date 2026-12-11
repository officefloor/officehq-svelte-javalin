-- The signed-in user whose open editor locks the claim; NULL when it is not locked. Saving or
-- cancelling the editor, or a change of the sheet's today, releases it.
ALTER TABLE claim ADD COLUMN locked_by VARCHAR(255);
