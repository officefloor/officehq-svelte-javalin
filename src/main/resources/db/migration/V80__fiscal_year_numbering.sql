-- Sheet-wide numbering restarts each fiscal year. A claim opened while per-period numbering is not in
-- force is numbered FY<yyyy>-<n>, counting from 1 within the fiscal year (by the sheet's fiscal start
-- month) its due-by falls in; the sequence is shared by the sheets of a tree. The last number given in
-- each fiscal year is kept in claim_sequence under seq_key 'FY<yyyy>'. Numbers already given (the old
-- plain sheet-wide numbers) stay as they are; sheet.last_claim_number is no longer advanced.
COMMENT ON TABLE claim_sequence IS 'Last number given per sequence: P<period id>, X (no period), FY<yyyy> (sheet-wide by fiscal year)';
