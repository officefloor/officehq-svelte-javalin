-- The sheet's retired grades: a grade (A, B or C) at most once per sheet. A retired grade cannot be
-- chosen for a new person or in an edit (the form, the quick-add bar's default grade, an import);
-- people already on it keep it.
CREATE TABLE grade_retired (
    id       BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    grade    VARCHAR(1)   NOT NULL,
    CONSTRAINT grade_retired_once UNIQUE (sheet_id, grade)
);
CREATE TRIGGER grade_retired_history AFTER INSERT, UPDATE, DELETE ON grade_retired FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
