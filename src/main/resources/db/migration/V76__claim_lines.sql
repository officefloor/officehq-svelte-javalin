-- A draft claim's lines: one per line of text, as <label> TAB <qty> TAB <unit>, oldest first; NULL: none.
-- With lines, the claim's amount is the quantities times the unit amounts added up.
ALTER TABLE claim ADD COLUMN lines VARCHAR(10000);

-- Re-create the history trigger so it reads the claim table's columns as they now are.
DROP TRIGGER claim_history;
CREATE TRIGGER claim_history AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
