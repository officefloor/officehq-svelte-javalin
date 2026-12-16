-- A person's tags: trimmed, lower-cased, repeats dropped, sorted and comma separated (null: none).
-- A claim counts for a tag in the tag totals when the claim or its person carries it.
ALTER TABLE person ADD COLUMN tags VARCHAR(2000);
