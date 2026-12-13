-- Sheet-wide numbering restarts each fiscal year: a claim opened under it is numbered FY<yyyy>-<n>,
-- from 1 within the fiscal year (by the opening sheet's fiscal start month) its due-by falls in, the
-- sequence shared by the sheets of a tree. This is the last number each sheet gave in each fiscal
-- year; the next is one after the highest any sheet of the tree gave. Numbers already given stay,
-- and sheet.last_claim_number is no longer advanced.
CREATE TABLE fiscal_year_number (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    fy       INT          NOT NULL,
    last     INT          NOT NULL,
    PRIMARY KEY (sheet_id, fy)
);
