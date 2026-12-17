-- A pool membership may carry a from-date and a to-date (inclusive; null: open on that side). A member
-- whose dates do not include the day the screen is worked out on is left out of the pool entirely.
-- The as-of trigger (V64/V69) is re-created around the change, as in V71.
DROP TRIGGER pool_member_undo;
ALTER TABLE pool_member ADD COLUMN from_date DATE;
ALTER TABLE pool_member ADD COLUMN to_date DATE;
CREATE TRIGGER pool_member_undo AFTER INSERT, UPDATE, DELETE ON pool_member FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';
