-- The user whose open editor holds the claim: no other user may open its editor until that user
-- saves or cancels it, or the sheet's today changes. NULL when the claim is not locked.
ALTER TABLE claim ADD COLUMN locked_by VARCHAR(255);
