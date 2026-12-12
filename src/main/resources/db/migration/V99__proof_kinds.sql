-- A proof has a kind, receipt or photo: the claim keeps how many of its proofs are photos (the rest,
-- every proof added before kinds, are receipts). The sheet's proof kinds, comma separated or NULL
-- (none), not dated: each kind a claim above the proof threshold needs a proof of.
ALTER TABLE claim ADD COLUMN proof_photos INT DEFAULT 0 NOT NULL;
ALTER TABLE sheet ADD COLUMN proof_kinds VARCHAR(100);
