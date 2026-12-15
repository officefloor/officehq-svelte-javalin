-- Period numbering. The sheet's period numbering from date (NULL: blank, off). While it is a date
-- and the sheet's today is on or after it, a claim opened is numbered within the period holding its
-- date, <period name>-<n>, or X-<n> when no period holds it; otherwise it takes the sheet-wide
-- number (last_claim_number), which period numbering does not advance. A claim's number, and the
-- number a correction names, are therefore text.
ALTER TABLE sheet ADD COLUMN period_numbering_from DATE;
ALTER TABLE claim ALTER COLUMN claim_number SET DATA TYPE VARCHAR(250);
ALTER TABLE claim ALTER COLUMN corrects SET DATA TYPE VARCHAR(250);
-- The last number given in each period sequence of a sheet: seq_key is 'P<period id>' for a
-- period, 'X' for claims in no period. Never reused.
CREATE TABLE claim_sequence (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    seq_key  VARCHAR(40)  NOT NULL,
    last_n   BIGINT       NOT NULL,
    PRIMARY KEY (sheet_id, seq_key)
);
