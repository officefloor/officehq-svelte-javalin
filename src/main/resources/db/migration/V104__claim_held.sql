-- Whether the claim is held: an OPEN or PENDING claim can be held and released. A held claim is left
-- out of every live total exactly as a held person's claims are (a figure a statement binds stays in).
ALTER TABLE claim ADD COLUMN held BOOLEAN DEFAULT FALSE NOT NULL;

-- Re-create the history trigger so it reads the claim table's columns as they now are.
DROP TRIGGER claim_history;
CREATE TRIGGER claim_history AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
