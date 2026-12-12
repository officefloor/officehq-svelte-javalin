-- Who opened the claim (the signed-in user); NULL for a claim never opened. That user cannot settle it.
ALTER TABLE claim ADD COLUMN opened_by VARCHAR(255);
