-- A person's own terms (whole days): when set, a new claim of the person is due by its date plus
-- these, before the terms of their grade or the sheet's. NULL: the person has no terms of their own.
ALTER TABLE person ADD COLUMN terms_days INT CHECK (terms_days >= 0);
