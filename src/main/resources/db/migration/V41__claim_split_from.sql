-- An OPEN claim can be split: the new claim it gives records the number of the claim it was split
-- from. Null for every other claim (the original included).
ALTER TABLE claim ADD COLUMN split_from VARCHAR(220);
