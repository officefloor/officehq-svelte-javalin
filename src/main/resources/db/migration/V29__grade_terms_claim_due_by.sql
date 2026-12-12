-- Terms per grade: a grade with a record here has its own terms (whole days); a grade without one
-- uses the sheet's terms.
CREATE TABLE grade_terms (
    sheet_id   VARCHAR(200) NOT NULL REFERENCES sheet (id),
    grade      CHAR(1)      NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    terms_days INT          NOT NULL CHECK (terms_days >= 0),
    PRIMARY KEY (sheet_id, grade)
);
-- A claim's due-by is fixed when the claim is created: its date plus the terms of its person's
-- grade in force on that date. Claims already stored take their date plus the sheet's terms now.
ALTER TABLE claim ADD COLUMN due_by DATE;
UPDATE claim cl SET due_by = DATEADD('DAY', (SELECT s.terms_days FROM sheet s WHERE s.id = cl.sheet_id), cl.claim_date);
ALTER TABLE claim ALTER COLUMN due_by SET NOT NULL;
