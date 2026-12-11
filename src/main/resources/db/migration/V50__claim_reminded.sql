-- The last sheet's-today on which a reminder was written for the claim (an OPEN or PENDING claim
-- may be reminded once per sheet's today). NULL: never reminded.
ALTER TABLE claim ADD COLUMN reminded DATE;

-- Re-create the history trigger so it reads the claim table's columns as they now are.
DROP TRIGGER claim_history;
CREATE TRIGGER claim_history AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
