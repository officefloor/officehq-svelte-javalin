-- The signed-in user who opened the claim; null until it is opened. The opener may not settle it.
ALTER TABLE claim ADD COLUMN opened_by VARCHAR(500);
