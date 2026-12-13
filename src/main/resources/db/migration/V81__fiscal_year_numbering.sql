-- Sheet-wide numbering restarts each fiscal year: a claim opened outside period numbering takes
-- FY<yyyy>-<n>, counting from 1 within the fiscal year (of the opening sheet's fiscal start month)
-- its due-by falls in. The sequence is shared by the sheet's tree: the next after the last given in
-- that fiscal year on any of its sheets. Numbers given before (1, 2, ...) stay as they are.
CREATE TABLE claim_number_fy (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    fy       INT          NOT NULL,
    last     BIGINT       NOT NULL,
    PRIMARY KEY (sheet_id, fy)
);
