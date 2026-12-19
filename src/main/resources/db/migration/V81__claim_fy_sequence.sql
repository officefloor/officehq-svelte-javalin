-- The sheet-wide claim numbering restarts each fiscal year: a sheet's last number given within a
-- fiscal year (fy, the yyyy of FY<yyyy>). The sheets of a tree share one sequence per fiscal year,
-- the next number being the one after the highest kept by any of them for that year. Numbers given
-- before (sheet.last_claim_number) stay as they are.
CREATE TABLE claim_fy_sequence (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    fy INT NOT NULL,
    last_number BIGINT NOT NULL,
    PRIMARY KEY (sheet_id, fy)
);
