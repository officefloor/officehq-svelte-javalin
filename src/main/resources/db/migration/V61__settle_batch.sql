-- A settle batch: a bulk settle that settles at least one claim (one that goes to PENDING counts)
-- takes the sheet's next batch number (1, 2, ...). Each claim it settles keeps that number; a claim
-- settled one at a time has none. The sheet keeps the last batch number given (0 for none).
ALTER TABLE sheet ADD COLUMN last_settle_batch BIGINT NOT NULL DEFAULT 0;
ALTER TABLE claim ADD COLUMN settle_batch BIGINT;
