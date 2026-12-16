-- The settle batch a claim was settled (or sent to PENDING) in: a bulk settle that settles at
-- least one claim is a batch, numbered 1, 2, ... per sheet; null for a claim settled on its own.
ALTER TABLE claim ADD COLUMN batch INT;
