-- Terms per grade: a grade with a row here has its own terms (days after a claim's date it is due
-- by); a grade without one uses the sheet's terms.
CREATE TABLE sheet_grade_terms (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    grade VARCHAR(1) NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    terms INT NOT NULL,
    PRIMARY KEY (sheet_id, grade)
);
-- A claim's due-by is fixed when the claim is created, from the terms of its person's grade then in
-- force on its date; it does not change when the terms or the claim's date change later. Claims
-- made before this take their date plus the sheet's terms.
ALTER TABLE claim ADD COLUMN due_by DATE;
UPDATE claim SET due_by = DATEADD(DAY, (SELECT s.terms FROM sheet s WHERE s.id = claim.sheet_id), claim_date);
ALTER TABLE claim ALTER COLUMN due_by SET NOT NULL;
