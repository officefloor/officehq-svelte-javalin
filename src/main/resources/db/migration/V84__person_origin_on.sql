-- The receiving sheet's today on which a transferred person arrived (null for anyone never
-- transferred): set by each transfer, so the transfer can be undone on that same day.
ALTER TABLE person ADD COLUMN origin_on DATE;
