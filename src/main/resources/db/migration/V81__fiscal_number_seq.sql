-- Sheet-wide numbering restarts each fiscal year: a claim opened from now on is numbered FY<yyyy>-<n>, within the
-- fiscal year (of its sheet's fiscal start month) holding its due-by; the sequence is shared across the sheet tree.
-- Each sheet records the last number it gave in each fiscal year (keyed by FY<yyyy>). Numbers already given stay.
CREATE TABLE fiscal_number_seq (
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    fiscal_year VARCHAR(20)  NOT NULL,
    last_number INT          NOT NULL,
    PRIMARY KEY (sheet_id, fiscal_year)
);
