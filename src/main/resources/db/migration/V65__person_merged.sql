-- A person merged into another: merged_into is the id of the person they were merged into (NULL:
-- not merged). A merged person is kept (so what the sheet kept as of past dates still holds them)
-- but is no longer on the sheet: they are listed nowhere and count in no total.
ALTER TABLE person ADD COLUMN merged_into BIGINT REFERENCES person (id);
