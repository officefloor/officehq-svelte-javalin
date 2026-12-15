-- A person's tags: trimmed, lower-cased, repeats dropped, sorted and joined by commas; NULL is none.
ALTER TABLE person ADD COLUMN tags VARCHAR(1000);
