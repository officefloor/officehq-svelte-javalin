-- A period's cap: the most OPEN or PENDING claims a person may have in it (claims belong to the
-- period containing their due-by); opening one more is refused. A whole number of at least 1;
-- NULL (blank) means none.
ALTER TABLE period ADD COLUMN claim_cap INT;
-- Re-create the period's history trigger so it reads the table as it now is (see V69).
DROP TRIGGER period_history;
CREATE TRIGGER period_history AFTER INSERT, UPDATE, DELETE ON period FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
