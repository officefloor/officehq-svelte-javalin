-- A rate may carry a to-date: it applies through that date. A claim dated after the to-date of the
-- rate that would apply to it (the latest from-date on or before its date) has no rate.
ALTER TABLE rate ADD COLUMN to_date DATE;
-- A statement binds such a claim to n/a: stated_na marks a claim bound with no figure because the
-- rate that would apply to it had ended; it keeps showing n/a until the next statement rebinds it.
ALTER TABLE claim ADD COLUMN stated_na BOOLEAN DEFAULT FALSE NOT NULL;
