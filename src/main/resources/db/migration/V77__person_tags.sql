-- A person's tags: comma separated, trimmed, lower-cased, without repeats and sorted (null: none).
-- A claim counts in a tag's total when it or its person carries the tag.
ALTER TABLE person ADD COLUMN tags VARCHAR(1000);
