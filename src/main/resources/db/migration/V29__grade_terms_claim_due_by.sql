-- Terms per grade: a grade with its own terms row uses them; a grade without uses the sheet's terms.
CREATE TABLE grade_terms (
    sheet_id VARCHAR(64) NOT NULL,
    grade    VARCHAR(1)  NOT NULL CHECK (grade IN ('A', 'B', 'C')),
    days     INT         NOT NULL,
    PRIMARY KEY (sheet_id, grade)
);
-- A claim's due-by is fixed when it is created: its date plus the terms of its person's grade in force
-- on its date. It does not move when the terms or the claim's date change later.
ALTER TABLE claim ADD COLUMN due_by DATE;
UPDATE claim c SET due_by = DATEADD(DAY, (SELECT s.terms FROM sheet s WHERE s.id = c.sheet_id), c.claim_date);
ALTER TABLE claim ALTER COLUMN due_by SET NOT NULL;
