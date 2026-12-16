-- A person's tags, as a claim's: trimmed, lower-cased, repeats dropped, sorted and joined by
-- commas ("a,b"); null when none. A claim counts for a tag it or its person carries.
ALTER TABLE person ADD COLUMN tags VARCHAR(2000);
