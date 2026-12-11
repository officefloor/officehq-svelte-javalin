-- A rate can carry a to-date: it is in force through that date. A claim dated after it, with no
-- later rate in force then, has no rate (n/a). NULL: in force until the next rate.
ALTER TABLE rate ADD COLUMN to_date DATE;
