-- A person's tags: trimmed, lower-cased, without repeats, sorted and comma separated. NULL: none.
ALTER TABLE person ADD COLUMN tags VARCHAR(2000);
