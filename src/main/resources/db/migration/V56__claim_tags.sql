-- A claim's tags: comma separated, trimmed, lower-cased, without repeats and sorted (null: none).
ALTER TABLE claim ADD COLUMN tags VARCHAR(1000);

-- Every tag ever used on a sheet, kept when the claim that carried it no longer does.
CREATE TABLE claim_tag_used (
    sheet_id VARCHAR(200) NOT NULL,
    tag VARCHAR(200) NOT NULL,
    PRIMARY KEY (sheet_id, tag)
);
