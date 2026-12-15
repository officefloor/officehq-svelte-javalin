-- A steward can withdraw a rate: the newest version of a grade and from-date is removed and the version
-- before it, when there is one, applies again (with none, the rate is gone). The withdrawal is logged in the
-- rate log (withdrawn, carrying the withdrawn version's values): as of a date, it undoes the latest version
-- of that grade and from-date set before it.
ALTER TABLE rate_log ADD COLUMN withdrawn BOOLEAN DEFAULT FALSE NOT NULL;
