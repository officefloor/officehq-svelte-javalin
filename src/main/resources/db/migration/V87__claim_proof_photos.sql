-- Of a claim's proofs, how many are photos; the rest are receipts.
ALTER TABLE claim ADD COLUMN proof_photos INT DEFAULT 0 NOT NULL;
