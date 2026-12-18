-- A claim's tags: trimmed, lower-cased, repeats dropped, sorted and comma separated (no spaces);
-- NULL when it has none. sheet_tag keeps every tag ever given to a claim on the sheet.
ALTER TABLE claim ADD COLUMN tags VARCHAR(2000);
CREATE TABLE sheet_tag (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    tag VARCHAR(500) NOT NULL,
    PRIMARY KEY (sheet_id, tag)
);
