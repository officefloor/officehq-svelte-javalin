-- Sheet-wide claim numbering restarts each fiscal year: a claim opened from now on is numbered
-- FY<yyyy>-<n>, counting from 1 within the fiscal year (see V78) of its due-by, the sequence shared
-- by all the sheets of a tree. Each sheet records the last number it gave in each fiscal year; the
-- next is one after the largest any sheet of the tree recorded for that year. Numbers already
-- given (sheet.last_claim_number) stay as they are.
CREATE TABLE sheet_fy_claim_number (
    sheet_id    VARCHAR(200) NOT NULL REFERENCES sheet (id),
    fiscal_year INT          NOT NULL,
    last_number BIGINT       NOT NULL,
    PRIMARY KEY (sheet_id, fiscal_year)
);
