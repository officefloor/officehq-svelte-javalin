-- A person's tags: comma separated, each trimmed and lower-cased, repeats dropped, sorted; null for none.
ALTER TABLE person ADD COLUMN tags VARCHAR(4000);
