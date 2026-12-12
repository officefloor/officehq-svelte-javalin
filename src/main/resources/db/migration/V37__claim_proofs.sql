-- A claim's proofs count, raised by one at a time.
ALTER TABLE claim ADD COLUMN proofs INT DEFAULT 0 NOT NULL;
