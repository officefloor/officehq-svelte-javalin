-- A claim's tags: trimmed, lower-cased, without repeats, sorted and comma separated ("a,b"); null when
-- it has none. Every tag ever used on a sheet is kept in sheet_tag, even once no claim carries it.
-- The as-of trigger (V50) is re-created around the change: altering the table would leave it bound
-- to the table's intermediate copy.
DROP TRIGGER claim_undo;
ALTER TABLE claim ADD COLUMN tags VARCHAR(2000);
CREATE TRIGGER claim_undo AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.UndoTrigger';

CREATE TABLE sheet_tag (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    sheet_id VARCHAR(200) NOT NULL,
    tag VARCHAR(220) NOT NULL,
    CONSTRAINT sheet_tag_unique UNIQUE (sheet_id, tag)
);
