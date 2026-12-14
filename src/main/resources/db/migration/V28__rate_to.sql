-- A rate may carry a to-date: it applies through that date. A claim dated after the to-date of the
-- rate that would apply to it (the latest from-date on or before the claim's date) has no rate.
ALTER TABLE rate ADD COLUMN to_date DATE;
-- A statement binds a claim's n/a when the rate that would apply to it has ended: it stays n/a
-- while the statement binds it, even once a later rate is set. (A claim stated with no rate at all
-- still stays live.)
ALTER TABLE claim ADD COLUMN stated_na BOOLEAN DEFAULT FALSE NOT NULL;
