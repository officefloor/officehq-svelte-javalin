-- The people a claim is shared with: one "<person id>=<share>" entry per holder, in the order they
-- were added, separated by ','; NULL for none. Each holder's due-total takes their share (in
-- percent, two decimals) of the claim's due; the claim's own person keeps the rest.
ALTER TABLE claim ADD COLUMN shares VARCHAR(4000);

-- Re-create the history trigger so it reads the claim table's columns as they now are.
DROP TRIGGER claim_history;
CREATE TRIGGER claim_history AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
