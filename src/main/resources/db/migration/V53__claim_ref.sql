-- A claim's external reference (surrounding spaces removed); NULL: none. Unique on its sheet
-- without regard to case (ref_key is the lower-cased reference).
ALTER TABLE claim ADD COLUMN ref VARCHAR(200);
ALTER TABLE claim ADD COLUMN ref_key VARCHAR(200) GENERATED ALWAYS AS (LOWER(ref));
ALTER TABLE claim ADD CONSTRAINT claim_ref_unique UNIQUE (sheet_id, ref_key);

-- Re-create the history trigger so it reads the claim table's columns as they now are.
DROP TRIGGER claim_history;
CREATE TRIGGER claim_history AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
