-- A claim's proofs count: raised by one at a time. A claim whose due is above the proof threshold in
-- force on its date (a dated setting, key proof-threshold; none when blank) cannot be settled or
-- approved while it has no proof.
ALTER TABLE claim ADD COLUMN proofs INT DEFAULT 0 NOT NULL;
