-- The signed-in user who opened the claim (DRAFT -> OPEN); NULL for a claim never opened. That
-- user may not settle it (four eyes).
ALTER TABLE claim ADD COLUMN opened_by VARCHAR(255);
