-- A claim's proofs count: raised by one at a time while the claim is neither SETTLED nor VOID and
-- its date is in no closed period. A claim whose due is above the proof threshold (a dated setting,
-- 'proof-threshold'; blank: none) in force on its date cannot be settled or approved while it has none.
ALTER TABLE claim ADD COLUMN proofs INT DEFAULT 0 NOT NULL;
