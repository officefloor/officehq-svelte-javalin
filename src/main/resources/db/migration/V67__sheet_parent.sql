-- A sheet may name a parent sheet, not dated: a grade with no rate in force on a date on this sheet
-- takes the parent's for that grade and date, then the parent's parent, up to three levels up.
-- It is kept apart from the sheet's row and carries no as-of trigger: the as-of view shows the
-- parent as set, with each ancestor's rates as they stood at the end of the as-of date.
CREATE TABLE sheet_parent (
    sheet_id  VARCHAR(200) PRIMARY KEY REFERENCES sheet (id),
    parent_id VARCHAR(200) NOT NULL REFERENCES sheet (id)
);
-- RATE_ON(sheet, grade, date): the grade's rate in force on the date for the sheet, its own else its
-- ancestors' (NULL: none), for use in queries.
CREATE ALIAS RATE_ON FOR 'net.officefloor.hq.app.Rates.rateOn';
-- V66 altered person_patron, which left its as-of trigger (V50) bound to the table's intermediate
-- copy: re-create it.
DROP TRIGGER person_patron_undo;
CREATE TRIGGER person_patron_undo AFTER INSERT, UPDATE, DELETE ON person_patron FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
