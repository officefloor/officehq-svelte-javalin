-- The sheet's today the person's retirement was recorded on; null while they are not retired, or
-- when not recorded (always there). A pool's cuts as they stood at the end of a past day count only
-- the retirements recorded by then.
ALTER TABLE person ADD COLUMN retired_on DATE;
