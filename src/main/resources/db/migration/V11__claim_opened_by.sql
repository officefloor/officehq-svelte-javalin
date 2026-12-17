-- Who opened a claim: the signed-in user who took it from DRAFT to OPEN. Empty for a draft;
-- voiding a claim clears it, as it does the number. The user who opened a claim cannot settle it.
ALTER TABLE claim ADD COLUMN opened_by VARCHAR(200);
