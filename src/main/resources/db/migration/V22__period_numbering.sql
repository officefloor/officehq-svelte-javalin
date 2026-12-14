-- Period numbering: while the sheet's period-numbering-from setting is a date and the sheet's today
-- is on or after it, a claim opened is numbered within its period (<period name>-<n>), or X-<n> when
-- it is in no period. A claim number is therefore text: a sheet-wide number ("1", "2", ...) or a
-- period number ("P1-1", "X-1"). corrects names such a number. claim_sequence holds the last number
-- handed out in each period's sequence (seq_key "period:<id>") and in the no-period one ("none");
-- like the sheet-wide sequence, a number is never handed out again. The sheet-wide sequence stays
-- in sheet.last_claim_number.
DROP INDEX claim_sheet_number;
ALTER TABLE claim ALTER COLUMN claim_number VARCHAR(600);
ALTER TABLE claim ALTER COLUMN corrects VARCHAR(600);
CREATE TABLE claim_sequence (
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    seq_key     VARCHAR(50)  NOT NULL,
    last_number INT          NOT NULL,
    PRIMARY KEY (sheet_id, seq_key)
);
