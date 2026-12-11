-- Every pool member's cut fixed when the period was closed or soft-closed, as it stood then: one
-- "<pool id>|<member key>=<cut>" entry per member, separated by ';' (an empty cut: none then).
-- NULL while the period is open; cleared when it is reopened.
ALTER TABLE period ADD COLUMN pool_cuts VARCHAR(1000000);
-- Re-create the period's history trigger so it reads the table as it now is (see V69).
DROP TRIGGER period_history;
CREATE TRIGGER period_history AFTER INSERT, UPDATE, DELETE ON period FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
