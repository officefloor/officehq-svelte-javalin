-- A sheet's period numbering from (null: off). While it is set and the sheet's today is on or after
-- it, a claim opened is numbered within its period: <period name>-<n>, counting from 1 in each
-- period; a claim in no period is numbered X-<n> in its own sequence. Claims opened otherwise take
-- the sheet-wide number (sheet.last_claim_number), which carries on when the setting is cleared.
-- A claim number, and the number a correction names, are therefore text.
ALTER TABLE sheet ADD COLUMN period_numbering_from DATE;
ALTER TABLE claim DROP CONSTRAINT claim_number_unique;
ALTER TABLE claim ALTER COLUMN claim_number VARCHAR(600);
ALTER TABLE claim ALTER COLUMN corrects VARCHAR(600);
-- The last number given out in each per-period sequence of a sheet: seq_key is 'P<period id>' for
-- a period's sequence and 'X' for claims in no period.
CREATE TABLE claim_sequence (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    seq_key  VARCHAR(50)  NOT NULL,
    last_n   INT          NOT NULL,
    PRIMARY KEY (sheet_id, seq_key)
);
