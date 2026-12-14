-- A person's tags: trimmed, lower-cased, repeats dropped, sorted and comma joined (null when none).
-- A claim counts in a tag's due-total when the claim or its person carries the tag.
ALTER TABLE person ADD COLUMN tags VARCHAR(2000);
