-- Settle batches: a bulk settle that settles (or puts PENDING) at least one claim is a batch,
-- numbered 1, 2, ... per sheet. The sheet keeps the number of its last batch (0: none yet); a claim
-- settled by a batch keeps that batch's number (NULL: not settled by a batch).
ALTER TABLE sheet ADD COLUMN settle_batch INT DEFAULT 0 NOT NULL;
ALTER TABLE claim ADD COLUMN settle_batch INT;
