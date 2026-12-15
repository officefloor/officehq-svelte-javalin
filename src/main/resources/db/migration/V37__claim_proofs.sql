-- A claim's proofs count: raised by one at a time, on a claim that is neither SETTLED nor VOID and is outside
-- every closed period. A claim whose due is above the proof threshold in force on its date (a dated setting,
-- setting_value key proof-threshold; blank: none) cannot be settled or approved while its proofs count is 0.
ALTER TABLE claim ADD COLUMN proofs INT NOT NULL DEFAULT 0;
