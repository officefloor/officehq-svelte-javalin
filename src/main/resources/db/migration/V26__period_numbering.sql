-- Period numbering: from this date (NULL: blank, off) a claim opened while the sheet's today is on or
-- after it is numbered within its period, <period name>-<n>, or X-<n> when it is in no period.
ALTER TABLE sheet ADD COLUMN period_numbering_from DATE;

-- A claim's number as shown: the sheet-wide number (claim_number) as text, or its number within its
-- period (claim_number NULL then). NULL while the claim has none. Unique on the sheet.
ALTER TABLE claim ADD COLUMN claim_label VARCHAR(220);
UPDATE claim SET claim_label = CAST(claim_number AS VARCHAR) WHERE claim_number IS NOT NULL;
CREATE UNIQUE INDEX claim_sheet_label ON claim (sheet_id, claim_label);

-- A correction names the claim it corrects by its shown number.
ALTER TABLE claim ALTER COLUMN corrects SET DATA TYPE VARCHAR(220);

-- The last number given within each period's sequence (keyed by its prefix: the period's name, or X).
CREATE TABLE period_number_seq (
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    prefix      VARCHAR(200) NOT NULL,
    last_number INT          NOT NULL,
    PRIMARY KEY (sheet_id, prefix)
);
