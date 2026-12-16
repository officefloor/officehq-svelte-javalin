-- A claim's tags: trimmed, lower-cased, repeats dropped, sorted and comma separated (null: none).
ALTER TABLE claim ADD COLUMN tags VARCHAR(2000);
-- Every tag ever used on a sheet: it keeps its due-total even once no claim carries it.
CREATE TABLE sheet_tag (
    sheet_id VARCHAR(200) NOT NULL,
    tag VARCHAR(200) NOT NULL,
    PRIMARY KEY (sheet_id, tag)
);
