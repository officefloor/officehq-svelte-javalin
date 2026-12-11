-- The signed-in user who opened the claim; NULL for a claim never opened. The opener may not settle it.
ALTER TABLE claim ADD COLUMN opened_by VARCHAR(255);
