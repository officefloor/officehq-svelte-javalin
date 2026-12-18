-- A rate is kept as versions: setting a rate for a grade and from-date that already exist keeps the
-- value it replaces as an older version and adds a new one. The rate row holds the newest version (the
-- one in force) and its number, the count of versions it has had (1 for the first).
-- The as-of trigger (V50) is re-created around the change: altering the table would leave it bound
-- to the table's intermediate copy.
DROP TRIGGER rate_undo;
ALTER TABLE rate ADD COLUMN version INT DEFAULT 1 NOT NULL;
CREATE TRIGGER rate_undo AFTER INSERT, UPDATE, DELETE ON rate FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';

-- Every version of each rate, its number counting from 1 per sheet, grade and from-date.
CREATE TABLE rate_version (
    id        BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id  VARCHAR(200)  NOT NULL,
    grade     CHAR(1)       NOT NULL,
    from_date DATE,
    version   INT           NOT NULL,
    pct       DECIMAL(5, 2) NOT NULL,
    to_date   DATE
);
CREATE INDEX rate_version_sheet ON rate_version (sheet_id, grade, from_date, version);
INSERT INTO rate_version (sheet_id, grade, from_date, version, pct, to_date)
    SELECT sheet_id, grade, from_date, 1, pct, to_date FROM rate;
CREATE TRIGGER rate_version_undo AFTER INSERT, UPDATE, DELETE ON rate_version FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
