-- Bulk settle batches: a bulk settle that settles (or sends to PENDING) at least one claim is the
-- sheet's next batch. A claim keeps the number of the batch that settled it (null when settled
-- one at a time); the sheet keeps the number of its last batch (null when there has been none).
ALTER TABLE claim ADD COLUMN batch INT;
ALTER TABLE sheet ADD COLUMN last_batch INT;
