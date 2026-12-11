-- A bulk settle that settles at least one claim (one left PENDING counts) is a batch, numbered
-- 1, 2, ... on its sheet in the order the batches happen. The sheet keeps the number of its last
-- batch (0: none yet); each claim a batch settled keeps the batch's number (NULL: none, as for a
-- claim settled one at a time).
ALTER TABLE sheet ADD COLUMN last_batch INT NOT NULL DEFAULT 0;
ALTER TABLE claim ADD COLUMN batch INT;
