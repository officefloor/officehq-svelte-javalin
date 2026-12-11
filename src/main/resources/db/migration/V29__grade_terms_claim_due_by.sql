-- Terms per grade: a grade with a row here has its own terms; any other grade uses the sheet's terms.
CREATE TABLE sheet_grade_terms (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    grade    CHAR(1)      NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    terms    INT          NOT NULL,
    PRIMARY KEY (sheet_id, grade)
);

-- A claim's due-by is fixed when it is created: its date plus the terms of its person's grade in
-- force on that date. Claims already stored take their date plus the sheet's terms.
ALTER TABLE claim ADD COLUMN due_by DATE;
UPDATE claim c SET due_by = DATEADD('DAY', (SELECT s.terms FROM sheet s WHERE s.id = c.sheet_id), c.claim_date);
ALTER TABLE claim ALTER COLUMN due_by SET NOT NULL;
