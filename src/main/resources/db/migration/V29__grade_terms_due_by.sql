-- Terms per grade: a grade without a row here uses the sheet's terms.
CREATE TABLE grade_terms (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    grade    VARCHAR(1)   NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    terms    INT          NOT NULL CHECK (terms >= 0),
    PRIMARY KEY (sheet_id, grade)
);
-- A claim's due-by is fixed when it is created; existing claims take their date plus the sheet's terms.
ALTER TABLE claim ADD COLUMN due_by DATE;
UPDATE claim cl SET due_by = DATEADD('DAY', (SELECT s.terms FROM sheet s WHERE s.id = cl.sheet_id), cl.claim_date);
ALTER TABLE claim ALTER COLUMN due_by SET NOT NULL;
