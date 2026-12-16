-- The signed-in user who opened the claim; null until it is opened. That user cannot settle it.
ALTER TABLE claim ADD COLUMN opened_by VARCHAR(255);
