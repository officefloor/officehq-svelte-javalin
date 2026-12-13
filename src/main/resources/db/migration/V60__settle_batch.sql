-- Settle batches: a bulk settle that settles at least one claim (one sent to PENDING counts) is a
-- batch, numbered 1, 2, ... per sheet in the order they happen. The sheet keeps its last batch's
-- number (null: none yet); each claim settled by a batch keeps that batch's number (null: none).
ALTER TABLE sheet ADD COLUMN last_settle_batch INT;
ALTER TABLE claim ADD COLUMN settle_batch INT;
