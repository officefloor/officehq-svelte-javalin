-- Terms per grade: a grade with a row here uses its own terms (whole days); a grade without one
-- uses the sheet's terms.
CREATE TABLE grade_terms (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    grade    VARCHAR(10)  NOT NULL,
    terms    INT          NOT NULL,
    PRIMARY KEY (sheet_id, grade)
);
-- A claim's due-by, fixed when the claim is created: its date plus the terms of its person's grade
-- in force on that date. Later changes to the terms or to the claim's date do not alter it.
ALTER TABLE claim ADD COLUMN due_by DATE;
UPDATE claim SET due_by = DATEADD(DAY, (SELECT s.terms FROM sheet s WHERE s.id = claim.sheet_id), claim_date);
