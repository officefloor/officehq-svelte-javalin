-- Period numbering from (null: off). While it is set and the sheet's today is on or after it, a
-- claim opened is numbered within its period: <period name>-<n>, from 1 in each period; a claim in
-- no period is X-<n> in a sequence of its own. Claims opened otherwise take the sheet-wide number,
-- whose sequence (sheet.last_claim_number) carries on. A claim's number (and the number a
-- correction names) is therefore text: "7", "P2-1", "X-3".
ALTER TABLE sheet ADD COLUMN period_numbering_from DATE;
DROP INDEX claim_sheet_number;
ALTER TABLE claim ALTER COLUMN number SET DATA TYPE VARCHAR(600);
ALTER TABLE claim ALTER COLUMN corrects SET DATA TYPE VARCHAR(600);
CREATE UNIQUE INDEX claim_sheet_number ON claim (sheet_id, number);
-- The last number given in each period sequence of a sheet, keyed by the number's prefix (the
-- period's name, or X for no period), so no two claims of a sheet share a number.
CREATE TABLE period_number (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    prefix   VARCHAR(500) NOT NULL,
    last     INT          NOT NULL,
    PRIMARY KEY (sheet_id, prefix)
);
