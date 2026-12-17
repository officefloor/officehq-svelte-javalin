-- A claim's proofs count: raised by one at a time (not on a SETTLED or VOID claim, nor on one dated
-- inside a closed period). A claim whose due is above the sheet's proof threshold (setting_value key
-- 'proof-threshold', dated; none when blank or never set) in force on its date cannot be settled or
-- approved while its proofs count is 0.
ALTER TABLE claim ADD COLUMN proofs INT DEFAULT 0 NOT NULL;
