-- A person can be retired from a date: null while they are not retired. A person with a retirement
-- date counts as retired at once, whatever the date; claims dated after it are refused.
ALTER TABLE person ADD COLUMN retired_from DATE;
