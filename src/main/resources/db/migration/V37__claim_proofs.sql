-- A claim's proofs count: raised by one with each proof added (not on a SETTLED or VOID claim, nor
-- on one dated in a closed period). A claim whose due is above the sheet's proof threshold in force
-- on its date cannot be settled or approved while it has no proofs.
ALTER TABLE claim ADD COLUMN proofs INT DEFAULT 0 NOT NULL;
