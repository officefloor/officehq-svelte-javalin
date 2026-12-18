-- A bulk settle that settles (or makes PENDING) at least one claim is a batch, numbered 1, 2, ...
-- on the sheet in the order the batches happen. The sheet keeps the number of its last batch (0 for
-- none); each claim settled by a batch keeps that batch's number (null when settled one at a time,
-- or never settled).
ALTER TABLE sheet ADD COLUMN settle_batch INT DEFAULT 0 NOT NULL;
ALTER TABLE claim ADD COLUMN settle_batch INT;
