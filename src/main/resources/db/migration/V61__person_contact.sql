-- A person's contact: a text stored trimmed and lower-cased, NULL for none. No two people on a
-- sheet share one (checked by the app when a person is added or saved).
ALTER TABLE person ADD COLUMN contact VARCHAR(255);
