-- Period numbering: from this date (null: off), a claim opened while the sheet's today is on or
-- after it is numbered within the period its date falls in, <period name>-<n>, or X-<n> when it is
-- in no period. Claims numbered before keep their sheet-wide numbers (1, 2, ...), and the sheet-wide
-- sequence (sheet.last_claim_number) continues when the setting is cleared. A number (and the
-- number a correction names) is therefore text.
ALTER TABLE sheet ADD COLUMN period_numbering_from DATE;
ALTER TABLE claim ALTER COLUMN number SET DATA TYPE VARCHAR(220);
ALTER TABLE claim ALTER COLUMN corrects SET DATA TYPE VARCHAR(220);
-- The last number given in each period's sequence (seq: the period's id, or 'X' for no period).
CREATE TABLE claim_number_seq (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    seq      VARCHAR(40)  NOT NULL,
    last     BIGINT       NOT NULL,
    PRIMARY KEY (sheet_id, seq)
);
