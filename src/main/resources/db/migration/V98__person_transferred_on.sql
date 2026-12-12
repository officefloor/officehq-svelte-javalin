-- The sheet's today on the day a person arrived on it by a transfer (NULL: they did not arrive by a
-- transfer), so the transfer can be undone on that day only.
ALTER TABLE person ADD COLUMN transferred_on DATE;
