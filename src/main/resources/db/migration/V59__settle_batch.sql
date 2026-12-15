-- A bulk settle that settles at least one claim is a batch, numbered 1, 2, ... on its sheet; the sheet
-- keeps how many it has had, and each claim settled by one keeps its number (null for none).
ALTER TABLE sheet ADD COLUMN settle_batches INT NOT NULL DEFAULT 0;
ALTER TABLE claim ADD COLUMN settle_batch INT;
