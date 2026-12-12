-- Who opened a claim: set when it is opened, cleared (with its number) when it is voided. NULL for a
-- draft. The user who opened a claim cannot settle it.
ALTER TABLE claim ADD COLUMN opened_by VARCHAR(200);
