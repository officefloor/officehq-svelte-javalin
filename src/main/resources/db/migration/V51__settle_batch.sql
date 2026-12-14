-- A bulk settle that settles at least one claim is a batch, numbered 1, 2, ... per sheet.
-- last_settle_batch is the sheet's last batch number (null: none yet); a claim's settle_batch is
-- the batch that settled it (null: not settled by a batch).
ALTER TABLE sheet ADD COLUMN last_settle_batch INT;
ALTER TABLE claim ADD COLUMN settle_batch INT;
