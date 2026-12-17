-- The sheet's period numbering: from this date (blank, NULL, means off), while the sheet's today is
-- on or after it, a claim opened is numbered within its period: <period name>-<n>, counting from 1
-- in each period; a claim in no period is numbered X-<n> in a sequence of its own. Claims opened
-- otherwise take the sheet-wide number (last_claim_number), which carries on where it left off.
ALTER TABLE sheet ADD COLUMN period_numbering_from DATE;
-- A claim's number (and the number a correction names) is now a label: "7", "P2-1" or "X-3".
ALTER TABLE claim ALTER COLUMN number SET DATA TYPE VARCHAR(220);
ALTER TABLE claim ALTER COLUMN corrects SET DATA TYPE VARCHAR(220);
-- The last number given in each period's sequence on a sheet (seq_key: the period's id, or 'X' for
-- claims in no period). Never reused, like the sheet-wide number.
CREATE TABLE claim_sequence (
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    seq_key     VARCHAR(40)  NOT NULL,
    last_number INT          NOT NULL,
    PRIMARY KEY (sheet_id, seq_key)
);
