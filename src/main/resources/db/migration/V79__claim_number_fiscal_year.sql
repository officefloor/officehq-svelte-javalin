-- Sheet-wide numbering restarts each fiscal year. A claim opened without period numbering in force
-- is numbered FY<yyyy>-<n>, counting from 1 within the fiscal year (by the sheet's fiscal start
-- month) of its due-by, the sequence shared across the sheet's tree. Each sheet's last number given
-- in a fiscal year is kept in claim_sequence under seq_key 'FY<yyyy>'; last_claim_number is no
-- longer advanced. Numbers already given stay as they are.
ALTER TABLE claim_sequence ALTER COLUMN seq_key SET DATA TYPE VARCHAR(40);
