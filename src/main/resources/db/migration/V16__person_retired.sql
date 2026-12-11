-- A person's retirement date: NULL for a person not retired. A person with one set counts as
-- retired at once, whatever the date; no claim of theirs may be dated after it.
ALTER TABLE person ADD COLUMN retired_from DATE;
