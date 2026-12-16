-- The date a person is retired from; null while they are not retired. A person with a date set
-- counts as retired at once, whatever the date. A claim dated after it is refused.
ALTER TABLE person ADD COLUMN retired_from DATE;
