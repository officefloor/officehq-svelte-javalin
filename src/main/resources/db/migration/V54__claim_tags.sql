-- A claim's tags: comma separated, each trimmed and lower-cased, without repeats, sorted; NULL: none.
ALTER TABLE claim ADD COLUMN tags VARCHAR(1000);

-- Every tag ever used on a sheet's claims: the sheet shows a due-total for each.
CREATE TABLE sheet_tag (
    sheet_id VARCHAR(200) NOT NULL,
    tag      VARCHAR(50)  NOT NULL,
    PRIMARY KEY (sheet_id, tag)
);

-- Re-create the history trigger so it reads the claim table's columns as they now are.
DROP TRIGGER claim_history;
CREATE TRIGGER claim_history AFTER INSERT, UPDATE, DELETE ON claim FOR EACH ROW CALL 'net.officefloor.hq.app.HistoryTrigger';
