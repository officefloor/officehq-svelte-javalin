-- The last sheet's today a reminder was written for the claim (null: never reminded).
ALTER TABLE claim ADD COLUMN reminded DATE;
