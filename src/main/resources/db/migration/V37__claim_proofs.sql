-- A claim's proofs count: raised by one at a time while the claim is neither SETTLED nor VOID.
-- A claim whose due is above the proof threshold (a dated setting, key proof-threshold) in force on
-- its date cannot be settled or approved while it is 0.
ALTER TABLE claim ADD COLUMN proofs INT NOT NULL DEFAULT 0;
