-- A sheet's period numbering from: while it is a date and the sheet's today is on or after it, a
-- claim opened is numbered within its period (<period name>-<n>), or X-<n> when in no period.
-- None (null) means off: claims take the sheet-wide number (sheet.last_claim_number).
ALTER TABLE sheet ADD COLUMN period_numbering_from DATE;
-- A claim's number, and the number a correction corrects, are now text: 12, P1-3 or X-2.
ALTER TABLE claim ALTER COLUMN claim_number SET DATA TYPE VARCHAR(600);
ALTER TABLE claim ALTER COLUMN corrects SET DATA TYPE VARCHAR(600);
-- The last number given in each period's sequence (period_id), or in the sequence of claims in no
-- period (period_id 0).
CREATE TABLE claim_sequence (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    period_id BIGINT NOT NULL,
    last_number BIGINT NOT NULL,
    PRIMARY KEY (sheet_id, period_id)
);
