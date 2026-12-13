-- A claim's tags: trimmed, lower-cased, without repeats, sorted and joined by commas (null: none).
ALTER TABLE claim ADD COLUMN tags VARCHAR(4000);
-- Every tag ever used on a sheet: the sheet shows a due-total for each, whether or not a claim still carries it.
CREATE TABLE sheet_tag (
    sheet_id VARCHAR(200) NOT NULL,
    tag VARCHAR(4000) NOT NULL,
    PRIMARY KEY (sheet_id, tag)
);
