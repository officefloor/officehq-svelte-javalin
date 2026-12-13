-- The user whose open editor locks a claim for everyone else (null: not locked); cleared when the
-- editor is saved or cancelled, or the sheet's today changes.
ALTER TABLE claim ADD COLUMN locked_by VARCHAR(200);
