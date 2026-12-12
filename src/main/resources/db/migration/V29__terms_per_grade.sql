-- Terms per grade: a grade with its own terms (days) uses them; a grade without uses the sheet's terms.
CREATE TABLE grade_terms (
    sheet_id VARCHAR(200) NOT NULL,
    grade    CHAR(1)      NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    terms    INT          NOT NULL,
    PRIMARY KEY (sheet_id, grade)
);
-- A claim's due-by is fixed when it is created: its date plus the terms of its person's grade in
-- force on its date. Later changes to the terms or to the claim's date do not move it.
ALTER TABLE claim ADD COLUMN due_by DATE;
UPDATE claim cl SET due_by = DATEADD(DAY, (SELECT s.terms FROM sheet s WHERE s.id = cl.sheet_id), cl.claim_date);
ALTER TABLE claim ALTER COLUMN due_by SET NOT NULL;
