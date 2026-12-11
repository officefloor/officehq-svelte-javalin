-- The user a steward assigned a REVIEW claim to, NULL for none. It stays on the claim once reviewed.
ALTER TABLE claim ADD COLUMN review_assigned VARCHAR(200);

-- Re-create the history trigger so it reads the claim table's columns as they now are.
DROP TRIGGER claim_history;
CREATE TRIGGER claim_history AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
