-- A claim's tags: trimmed, lower-cased, repeats dropped, sorted and joined by commas ("a,b");
-- null when it has none.
ALTER TABLE claim ADD COLUMN tags VARCHAR(2000);

-- Every tag ever used on a sheet (on a claim added, edited or split off another), kept when no
-- claim carries it any longer: the sheet shows a due-total for each.
CREATE TABLE sheet_tag (
    sheet_id VARCHAR(200) NOT NULL REFERENCES sheet (id),
    tag      VARCHAR(200) NOT NULL,
    PRIMARY KEY (sheet_id, tag)
);
