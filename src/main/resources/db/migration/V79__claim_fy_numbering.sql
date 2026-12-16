-- Sheet-wide numbering restarts each fiscal year: a claim opened (outside period numbering) is
-- numbered FY<yyyy>-<n>, from 1 within the fiscal year its due-by falls in, the sequence shared
-- across the sheet's tree. Each sheet keeps the last number it gave in each fiscal year; numbers
-- already given (and sheet.last_claim_number) stay as they are.
CREATE TABLE claim_fy_seq (
    sheet_id VARCHAR(200) NOT NULL,
    fiscal_year VARCHAR(20) NOT NULL,
    last_number INT NOT NULL,
    PRIMARY KEY (sheet_id, fiscal_year)
);
