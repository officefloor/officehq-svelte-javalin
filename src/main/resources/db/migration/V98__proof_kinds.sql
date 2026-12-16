-- A proof has a kind, receipt or photo: a claim's proofs count is the total, photo_proofs how many
-- of them are photos (the rest are receipts). The sheet's proof kinds (a comma separated list, blank
-- for none; not dated): while set, a claim whose due is above its proof threshold needs at least one
-- proof of each listed kind before it is settled or approved.
ALTER TABLE claim ADD COLUMN photo_proofs INT NOT NULL DEFAULT 0;
ALTER TABLE sheet ADD COLUMN proof_kinds VARCHAR(200);
