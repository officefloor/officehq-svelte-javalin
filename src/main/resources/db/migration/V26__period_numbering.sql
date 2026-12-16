-- Period numbering: while the sheet's period-numbering-from date is set and the sheet's today is
-- on or after it, a claim opened is numbered within the period its date falls in
-- (<period name>-<n>), or X-<n> when it falls in no period. A claim's number (and the number a
-- correction names) is therefore text. Each sequence's last number is kept per sheet, by prefix.
ALTER TABLE sheet ADD COLUMN period_numbering_from DATE;
ALTER TABLE claim DROP CONSTRAINT claim_number_unique;
ALTER TABLE claim ALTER COLUMN number SET DATA TYPE VARCHAR(120);
ALTER TABLE claim ALTER COLUMN corrects SET DATA TYPE VARCHAR(120);
ALTER TABLE claim ADD CONSTRAINT claim_number_unique UNIQUE (sheet_id, number);
CREATE TABLE claim_number_seq (
    sheet_id VARCHAR(200) NOT NULL,
    prefix VARCHAR(120) NOT NULL,
    last_number INT NOT NULL,
    PRIMARY KEY (sheet_id, prefix)
);
