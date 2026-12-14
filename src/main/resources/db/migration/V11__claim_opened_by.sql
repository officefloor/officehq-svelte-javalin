-- Who opened a claim (the signed-in user's name); NULL for a claim never opened. The user who
-- opened a claim cannot settle it (four eyes).
ALTER TABLE claim ADD COLUMN opened_by VARCHAR(200);
