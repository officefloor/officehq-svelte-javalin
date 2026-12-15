-- A proof has a kind, receipt or photo (receipt when none is chosen). A claim keeps its proofs count (proofs)
-- and how many of them are photos (proof_photos); the rest are receipts.
ALTER TABLE claim ADD COLUMN proof_photos INT NOT NULL DEFAULT 0;
-- The sheet's proof kinds: a comma separated list of kinds (undated; null: none). While set, a claim whose due is
-- above the proof threshold needs at least one proof of each listed kind before it can be settled or approved.
ALTER TABLE sheet ADD COLUMN proof_kinds VARCHAR(200);
