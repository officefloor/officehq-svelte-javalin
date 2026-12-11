-- A pool membership may carry a from-date and a to-date (both optional; the to-date never before
-- the from-date). A member whose dates do not include the sheet's today is left out of the pool.
ALTER TABLE pool_member ADD COLUMN from_date DATE;
ALTER TABLE pool_member ADD COLUMN to_date DATE;
ALTER TABLE pool_member ADD CONSTRAINT pool_member_dates
    CHECK (from_date IS NULL OR to_date IS NULL OR to_date >= from_date);
-- Re-create the pool_member history trigger so it reads the table as it now is (see V69).
DROP TRIGGER pool_member_history;
CREATE TRIGGER pool_member_history AFTER INSERT, UPDATE, DELETE ON pool_member FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
